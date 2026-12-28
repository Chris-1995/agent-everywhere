import contextlib
import base64
import gzip
import importlib.util
import io
import json
import os
import re
import shlex
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import unittest.mock
import urllib.error
import urllib.request
import wave
from pathlib import Path
from urllib.parse import parse_qs, urlparse

ROOT = Path(__file__).resolve().parents[1]


_BRIDGE_MODULE = None


def _load_bridge(state: Path):
    """A fresh Bridge over `state`; the module itself loads once."""
    global _BRIDGE_MODULE
    if _BRIDGE_MODULE is None:
        spec = importlib.util.spec_from_file_location("bridge", ROOT / "bridge.py")
        _BRIDGE_MODULE = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(_BRIDGE_MODULE)
    return _BRIDGE_MODULE.Bridge(Path(state))


class ChannelProfileTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def test_channel_is_stored_and_read(self):
        self.bridge.set_channel("ses_probe", {"channel": "car"})
        profile = self.bridge.get_channel("ses_probe")
        self.assertEqual(profile["channel"], "car")
        self.assertEqual(profile["outputs"], ["speaker"])

    def test_unknown_channel_falls_back_to_phone(self):
        profile = self.bridge.set_channel("ses_probe", {"channel": "does-not-exist"})
        self.assertEqual(profile["channel"], "phone")

    def test_context_card_contains_rules(self):
        self.bridge.set_channel("ses_probe", {"channel": "car"})
        card = self.bridge.context_card("ses_probe")
        self.assertIn("channel: car", card)
        self.assertIn("at most two sentences", card)

    def test_no_profile_no_card(self):
        self.assertEqual(self.bridge.context_card("ses_unknown"), "")

    def test_inputs_overridable(self):
        profile = self.bridge.set_channel(
            "ses_probe", {"channel": "notebook", "inputs": ["microphone"]})
        self.assertEqual(profile["inputs"], ["microphone"])

    def test_channel_update_keeps_stored_device_and_feature(self):
        self.bridge.set_channel(
            "ses_probe",
            {"channel": "notebook", "device": "desktop", "feature": "camera"},
        )
        profile = self.bridge.set_channel("ses_probe", {"channel": "notebook"})
        self.assertEqual(profile["device"], "desktop")
        self.assertEqual(profile["feature"], "camera")
        card = self.bridge.context_card("ses_probe")
        self.assertIn("device: desktop", card)
        self.assertIn("feature: camera", card)

        cleared = self.bridge.set_channel(
            "ses_probe", {"channel": "notebook", "device": "", "feature": ""})
        self.assertEqual(cleared["device"], "")
        self.assertEqual(cleared["feature"], "")


class ApiStatusTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def _fake_cli(self, stdout: str, stderr: str, returncode: int):
        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, returncode, stdout, stderr)
        self.bridge.subprocess.run = run

    def test_404_from_stderr(self):
        self._fake_cli(
            '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
            "HTTP 404 Not Found\n",
            1,
        )
        status, body = self.bridge.send_sentence("ses_x", "hello")
        self.assertEqual(status, 404)
        self.assertEqual(body["_tag"], "SessionNotFoundError")

    def test_200_from_stdout(self):
        self._fake_cli('{"data":{"id":"ses_x"}}', "", 0)
        status, body = self.bridge.create_session("probe")
        self.assertEqual(status, 200)
        self.assertEqual(body["data"]["id"], "ses_x")


class ActivityExtractionTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def _turn(self, part):
        raw = [
            {"id": "msg_u", "type": "user", "text": "go",
             "time": {"created": 1000}},
            {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
             "content": [part]},
        ]
        return self.bridge.turn_activity(raw, None, "msg_u")

    def test_shell_activity_summarizes_command(self):
        activity = self._turn({
            "type": "tool", "name": "shell",
            "state": {"status": "running",
                      "input": {"command": "pytest -q tests/"}},
        })
        self.assertEqual(activity, {
            "tool": "shell",
            "label": "Shell",
            "status": "running",
            "input": "pytest -q tests/",
        })

    def test_execute_activity_summarizes_code(self):
        activity = self._turn({
            "type": "tool", "name": "execute",
            "state": {"status": "completed",
                      "input": {"code": "print('hi')"}},
        })
        self.assertEqual(activity["tool"], "execute")
        self.assertEqual(activity["label"], "Execute")
        self.assertEqual(activity["status"], "completed")
        self.assertEqual(activity["input"], "print('hi')")

    def test_read_edit_and_search_activity_summaries(self):
        cases = [
            ("read", {"path": "docs/README.md"}, "Read", "docs/README.md"),
            ("edit", {"path": "bridge.py"}, "Edit", "bridge.py"),
            ("grep", {"query": "activity"}, "Search", "activity"),
        ]
        for name, tool_input, label, summary in cases:
            with self.subTest(name=name):
                activity = self._turn({
                    "type": "tool", "name": name,
                    "state": {"status": "running", "input": tool_input},
                })
                self.assertEqual(activity["label"], label)
                self.assertEqual(activity["input"], summary)

    def test_error_state_keeps_status_without_error_or_output(self):
        activity = self._turn({
            "type": "tool", "name": "shell",
            "state": {
                "status": "error",
                "input": {"command": "rm missing"},
                "error": {"message": "secret failure"},
                "content": [{"type": "text", "text": "secret tool output"}],
            },
        })
        self.assertEqual(activity["status"], "error")
        self.assertEqual(activity["input"], "rm missing")
        self.assertNotIn("secret", json.dumps(activity))
        self.assertNotIn("failure", json.dumps(activity))

    def test_reasoning_and_plain_tool_text_never_become_activity(self):
        raw = [
            {"id": "msg_u", "type": "user", "text": "go",
             "time": {"created": 1000}},
            {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
             "content": [
                 {"type": "reasoning", "text": "secret reasoning"},
                 {"type": "tool", "text": "secret tool output"},
                 {"type": "text", "text": "answer"},
             ]},
        ]
        self.assertIsNone(self.bridge.turn_activity(raw, None, "msg_u"))
        turns = self.bridge.chat_turns(raw)
        self.assertNotIn("activity", turns[1])
        self.assertNotIn("secret", json.dumps(turns))

    def test_activity_input_is_truncated_to_three_lines(self):
        command = "\n".join(f"line {n} " + "x" * 200 for n in range(1, 6))
        activity = self._turn({
            "type": "tool", "name": "shell",
            "state": {"status": "running", "input": {"command": command}},
        })
        self.assertEqual(len(activity["input"].split("\n")), 3)
        self.assertIn("…", activity["input"])
        self.assertLessEqual(len(activity["input"]), 3 * 80 + 2)

    def test_file_path_and_pattern_inputs_from_opencode_schema(self):
        cases = [
            ("read", {"filePath": "/home/pi/code/app.py"}, "Read", "/home/pi/code/app.py"),
            ("edit", {"filePath": "bridge.py", "oldString": "a", "newString": "b"},
             "Edit", "bridge.py"),
            ("grep", {"pattern": "latest activity", "path": "docs"},
             "Search", "latest activity"),
            ("glob", {"pattern": "**/*.py"}, "Search", "**/*.py"),
        ]
        for name, tool_input, label, summary in cases:
            with self.subTest(name=name):
                activity = self._turn({
                    "type": "tool", "name": name,
                    "state": {"status": "running", "input": tool_input},
                })
                self.assertEqual(activity["label"], label)
                self.assertEqual(activity["input"], summary)
                self.assertNotIn("oldString", json.dumps(activity))

    def test_unknown_tool_fallback_never_picks_output_fields(self):
        activity = self._turn({
            "type": "tool", "name": "custom_tool",
            "state": {
                "status": "completed",
                "input": {"content": "secret output", "stdout": "secret stdout",
                          "target": "item-1"},
                "output": "secret state output",
            },
        })
        self.assertEqual(activity["input"], "item-1")
        self.assertNotIn("secret", json.dumps(activity))

        only_output = self._turn({
            "type": "tool", "name": "custom_tool",
            "state": {
                "status": "completed",
                "input": {"content": "secret output", "result": "secret result"},
            },
        })
        self.assertEqual(only_output["input"], "")
        self.assertNotIn("secret", json.dumps(only_output))

    def test_streaming_tool_input_is_summarized_and_truncated(self):
        activity = self._turn({
            "type": "tool", "name": "shell",
            "state": {"status": "streaming",
                      "input": "one\ntwo\nthree\nfour"},
        })
        self.assertEqual(activity["status"], "streaming")
        self.assertEqual(len(activity["input"].split("\n")), 3)
        self.assertTrue(activity["input"].endswith("\u2026"))

    def test_activity_from_earlier_turn_does_not_leak_into_next_turn(self):
        raw = [
            {"id": "msg_u1", "type": "user", "text": "first",
             "time": {"created": 1000}},
            {"id": "msg_a1", "type": "assistant", "time": {"created": 2000},
             "content": [
                 {"type": "tool", "name": "shell",
                  "state": {"status": "completed", "input": {"command": "ls"}}},
                 {"type": "text", "text": "first answer"},
             ]},
            {"id": "msg_u2", "type": "user", "text": "second",
             "time": {"created": 3000}},
            {"id": "msg_a2", "type": "assistant", "time": {"created": 4000},
             "content": [{"type": "text", "text": "second answer"}]},
        ]
        self.assertIsNone(self.bridge.turn_activity(raw, None, "msg_u2"))
        turns = self.bridge.chat_turns(raw)
        self.assertNotIn("activity", turns[3])
        self.assertEqual(turns[1]["activity"]["input"], "ls")

    def test_history_keeps_activity_when_final_assistant_step_has_no_tool(self):
        raw = [
            {"id": "msg_u", "type": "user", "text": "go",
             "time": {"created": 1000}},
            {"id": "msg_a1", "type": "assistant", "time": {"created": 1500},
             "content": [{"type": "tool", "name": "execute",
                          "state": {"status": "completed",
                                    "input": {"code": "print(1)"}}}]},
            {"id": "msg_a2", "type": "assistant", "time": {"created": 2000},
             "content": [{"type": "text", "text": "done"}]},
        ]
        turns = self.bridge.chat_turns(raw)
        self.assertEqual(len(turns), 2)
        self.assertEqual(turns[1]["activity"], {
            "tool": "execute",
            "label": "Execute",
            "status": "completed",
            "input": "print(1)",
        })

    def test_history_uses_last_tool_activity_across_assistant_steps(self):
        raw = [
            {"id": "msg_u", "type": "user", "text": "go",
             "time": {"created": 1000}},
            {"id": "msg_a1", "type": "assistant", "time": {"created": 1500},
             "content": [{"type": "tool", "name": "shell",
                          "state": {"status": "completed",
                                    "input": {"command": "ls"}}}]},
            {"id": "msg_a2", "type": "assistant", "time": {"created": 2000},
             "content": [
                 {"type": "tool", "name": "read",
                  "state": {"status": "error",
                            "input": {"path": "bridge.py"},
                            "content": [{"type": "text", "text": "output"}]}},
                 {"type": "text", "text": "done"},
             ]},
        ]
        turns = self.bridge.chat_turns(raw)
        self.assertEqual(len(turns), 2)
        self.assertEqual(turns[1]["activity"], {
            "tool": "read",
            "label": "Read",
            "status": "error",
            "input": "bridge.py",
        })
        self.assertNotIn("output", json.dumps(turns[1]["activity"]))


class CarPageHtmlTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    HTML = """
        <!doctype html><html><head><title>Choose a plan</title>
        <style>.x{color:red}</style><script>window.x=1</script></head><body>
        <h1>Choose a plan</h1><p>Pick one option.</p>
        <form>
          <fieldset><legend>Plan</legend>
            <label><input type="radio" name="plan" value="starter" checked>
              Starter <span>free</span></label>
            <label><input type="radio" name="plan" value="pro"> Pro</label>
          </fieldset>
          <label>Note <textarea name="note" placeholder="Write here">hello</textarea></label>
          <label for="email">Email</label>
          <input id="email" type="email" value="a@b.c">
          <button id="go">Send answer</button>
          <button disabled>Cancel</button>
        </form>
        <ul><li>First item</li><li>Second item</li></ul>
        <table><tr><td>does not fit</td></tr></table>
        <svg><circle cx="1" cy="1" r="1"/></svg>
        <img src="https://example.test/diagram.png" alt="Diagram">
        </body></html>
    """

    def test_converts_supported_html_to_car_page_blocks(self):
        url = "https://example.test:4387/session/abc"
        page = self.bridge.lavish_html_to_car_page(self.HTML, url)

        self.assertEqual(page["url"], url)
        self.assertEqual(page["title"], "Choose a plan")
        self.assertEqual(page["phone_hint"], "Full page on the phone")
        types = [block["type"] for block in page["blocks"]]
        self.assertIn("text", types)
        self.assertIn("radio", types)
        self.assertIn("input", types)
        self.assertIn("buttons", types)
        self.assertIn("rows", types)
        self.assertIn("image", types)
        # Script/style/head text must not become rows.
        all_text = " ".join(
            block.get("text", "") + " " + block.get("label", "")
            for block in page["blocks"]
        )
        self.assertNotIn("color:red", all_text)
        self.assertNotIn("window.x", all_text)

        radio = next(block for block in page["blocks"] if block["type"] == "radio")
        self.assertEqual(radio["id"], "plan")
        self.assertEqual(radio["label"], "Plan")
        self.assertEqual(
            [(o["id"], o["label"], o["selected"]) for o in radio["options"]],
            [("starter", "Starter free", True), ("pro", "Pro", False)],
        )

        inputs = [block for block in page["blocks"] if block["type"] == "input"]
        note = next(block for block in inputs if block["id"] == "note")
        self.assertEqual(note["label"], "Note")
        self.assertEqual(note["value"], "hello")
        self.assertEqual(note["placeholder"], "Write here")
        self.assertTrue(note["multiline"])
        email = next(block for block in inputs if block["id"] == "email")
        self.assertEqual(email["label"], "Email")
        self.assertEqual(email["value"], "a@b.c")

        buttons = next(block for block in page["blocks"] if block["type"] == "buttons")
        self.assertEqual(
            [(b["id"], b["label"], b["enabled"]) for b in buttons["items"]],
            [("go", "Send answer", True), ("button-1", "Cancel", False)],
        )

        rows = next(block for block in page["blocks"] if block["type"] == "rows")
        self.assertEqual([item["title"] for item in rows["items"]],
                         ["First item", "Second item"])

        image = next(block for block in page["blocks"] if block["type"] == "image")
        self.assertEqual(image["url"], "https://example.test/diagram.png")
        self.assertEqual(image["alt"], "Diagram")

        self.assertIn("table", page["fallback"])
        self.assertIn("svg", page["fallback"])
        self.assertNotIn("does not fit", all_text)

    def test_data_image_urls_fall_back_to_the_summary(self):
        html = '<h1>Chart</h1><img src="data:image/png;base64,AAAA" alt="Chart">'
        page = self.bridge.lavish_html_to_car_page(html)
        self.assertFalse(any(block["type"] == "image" for block in page["blocks"]))
        self.assertIn("img", page["fallback"])
        self.assertEqual(page["phone_hint"], "Full page on the phone")

    def test_limits_long_text_and_unsupported_controls_summary(self):
        html = "<h1>" + ("x" * 500) + "</h1><select><option>a</option></select>"
        page = self.bridge.lavish_html_to_car_page(html)
        text = next(block for block in page["blocks"] if block["type"] == "text")
        self.assertLessEqual(len(text["text"]), self.bridge.CAR_PAGE_TEXT_MAX)
        self.assertIn("select", page["fallback"])
        self.assertIn("Full page on the phone", page["phone_hint"] or "Full page on the phone")

    def test_truncated_paragraph_reports_more_text_in_fallback(self):
        html = "<p>" + ("word " * 100) + "</p>"
        page = self.bridge.lavish_html_to_car_page(html)
        text = next(block for block in page["blocks"] if block["type"] == "text")
        self.assertEqual(len(text["text"]), self.bridge.CAR_PAGE_TEXT_MAX)
        self.assertTrue(text["text"].endswith("…"))
        self.assertIn("more text", page["fallback"])

    def test_generated_text_ids_do_not_collide_with_element_ids(self):
        html = '<h1>Form</h1><input id="text-1" name="note">'
        page = self.bridge.lavish_html_to_car_page(html)
        ids = [block["id"] for block in page["blocks"]
               if block["type"] in ("text", "input")]
        self.assertEqual(len(ids), len(set(ids)))

    def test_apply_interaction_updates_radio_input_and_rejects_unknown(self):
        page = self.bridge.lavish_html_to_car_page(self.HTML)
        updated, prompt, label = self.bridge.apply_car_page_interaction(
            page, "plan", "select", "pro")
        radio = next(block for block in updated["blocks"] if block["type"] == "radio")
        self.assertEqual(
            [o["id"] for o in radio["options"] if o["selected"]], ["pro"])
        self.assertIn("Lavish page: Plan = Pro", prompt)
        self.assertEqual(label, "Plan")
        # The original model is not mutated.
        original = next(block for block in page["blocks"] if block["type"] == "radio")
        self.assertEqual([o["id"] for o in original["options"] if o["selected"]], ["starter"])

        updated, prompt, _ = self.bridge.apply_car_page_interaction(
            page, "note", "input", "drive safely")
        note = next(block for block in updated["blocks"] if block["type"] == "input"
                    and block["id"] == "note")
        self.assertEqual(note["value"], "drive safely")
        self.assertIn("drive safely", prompt)

        _, prompt, _ = self.bridge.apply_car_page_interaction(page, "go", "button")
        self.assertIn("Send answer", prompt)

        for args in (
            ("missing", "button", ""),
            ("pro", "select", ""),
            ("plan", "select", "unknown"),
            ("button-1", "button", ""),
            ("plan", "explode", ""),
        ):
            with self.subTest(args=args):
                with self.assertRaises(ValueError):
                    self.bridge.apply_car_page_interaction(page, *args)

    def test_capped_options_buttons_and_list_items_are_reported_in_fallback(self):
        radios = "".join(
            f'<label><input type="radio" name="plan" value="v{i}">Choice {i}</label>'
            for i in range(6)
        )
        buttons = "".join(f"<button id=\"b{i}\">Button {i}</button>" for i in range(6))
        items = "".join(f"<li>Item {i}</li>" for i in range(8))
        html = f"<form>{radios}{buttons}</form><ul>{items}</ul>"
        page = self.bridge.lavish_html_to_car_page(html)
        radio = next(block for block in page["blocks"] if block["type"] == "radio")
        self.assertEqual(len(radio["options"]), self.bridge.CAR_PAGE_MAX_OPTIONS)
        buttons_block = next(block for block in page["blocks"] if block["type"] == "buttons")
        self.assertEqual(len(buttons_block["items"]), self.bridge.CAR_PAGE_MAX_OPTIONS)
        rows = next(block for block in page["blocks"] if block["type"] == "rows")
        self.assertEqual(len(rows["items"]), self.bridge.CAR_PAGE_MAX_ROWS)
        self.assertIn("more radio options", page["fallback"])
        self.assertIn("more buttons", page["fallback"])
        self.assertIn("more list items", page["fallback"])
        self.assertEqual(page["phone_hint"], "Full page on the phone")

    def test_delivers_host_safe_truncated_rows_with_more_on_the_phone(self):
        paragraphs = "".join(
            f"<p>{('W' * 200)} {index}</p>" for index in range(10)
        )
        page = self.bridge.lavish_html_to_car_page(paragraphs)
        rows = page["rows"]

        self.assertLessEqual(
            len(rows),
            self.bridge.CAR_PAGE_MAX_ROWS - self.bridge.CAR_PAGE_CAR_RESERVE,
        )
        for row in rows:
            self.assertLessEqual(len(row["title"]), self.bridge.CAR_PAGE_ROW_TITLE_MAX)
            self.assertLessEqual(
                len(row.get("text", "")), self.bridge.CAR_PAGE_ROW_TEXT_MAX
            )
        self.assertEqual(rows[-1]["title"], "More on the phone")
        self.assertEqual(rows[-1]["text"], "Full page on the phone")

    def test_single_input_emits_truncated_speak_row_within_the_budget(self):
        html = ("<p>Intro</p><label>Notiz <textarea name='note'>"
                + "x" * 300 + "</textarea></label>")
        page = self.bridge.lavish_html_to_car_page(html)
        rows = page["rows"]

        speak = next(row for row in rows if row.get("action") == "speak")
        self.assertEqual(speak["title"], "Speak answer")
        self.assertEqual(speak["element"], "note")
        self.assertTrue(speak.get("mic"))
        self.assertLessEqual(len(speak["text"]), self.bridge.CAR_PAGE_ROW_TEXT_MAX)
        self.assertTrue(speak["text"].endswith("…"))
        self.assertLessEqual(
            len(rows),
            self.bridge.CAR_PAGE_MAX_ROWS - self.bridge.CAR_PAGE_CAR_RESERVE,
        )

    def test_many_inputs_emit_microphone_rows_and_more_fields_summary(self):
        fields = "".join(
            f"<label>Field {index}<input name='f{index}' value='v{index}'></label>"
            for index in range(7)
        )
        page = self.bridge.lavish_html_to_car_page(f"<form>{fields}</form>")
        rows = page["rows"]

        self.assertLessEqual(
            len(rows),
            self.bridge.CAR_PAGE_MAX_ROWS - self.bridge.CAR_PAGE_CAR_RESERVE,
        )
        summary = next(row for row in rows if row["title"] == "More fields on the phone")
        self.assertIn("more fields", summary["text"])
        self.assertIn("Full page on the phone", summary["text"])
        input_rows = [row for row in rows if row.get("action") == "input"]
        self.assertGreaterEqual(len(input_rows), 1)
        self.assertTrue(rows[-1].get("mic"))
        for row in rows:
            self.assertLessEqual(len(row["title"]), self.bridge.CAR_PAGE_ROW_TITLE_MAX)
            self.assertLessEqual(
                len(row.get("text", "")), self.bridge.CAR_PAGE_ROW_TEXT_MAX
            )

    def test_unsupported_blocks_keep_fallback_row_and_phone_hint(self):
        html = "<p>Intro</p><table><tr><td>x</td></tr></table>"
        page = self.bridge.lavish_html_to_car_page(html)
        rows = page["rows"]

        self.assertEqual(rows[-1]["title"], "Not shown here: table.")
        self.assertEqual(rows[-1]["text"], "Full page on the phone")
        self.assertLessEqual(
            len(rows),
            self.bridge.CAR_PAGE_MAX_ROWS - self.bridge.CAR_PAGE_CAR_RESERVE,
        )

    def test_interaction_recomputes_the_delivered_rows(self):
        radio_html = """<form><fieldset><legend>Plan</legend>
            <label><input type="radio" name="plan" value="a" checked>A</label>
            <label><input type="radio" name="plan" value="b">B</label>
            </fieldset></form>"""
        page = self.bridge.lavish_html_to_car_page(radio_html)
        updated, _, _ = self.bridge.apply_car_page_interaction(
            page, "plan", "select", "b")
        row_b = next(row for row in updated["rows"] if row.get("option") == "b")
        self.assertIn("Selected", row_b["text"])

        input_html = """<label>Note <textarea name="note">hi</textarea></label>"""
        page = self.bridge.lavish_html_to_car_page(input_html)
        updated, _, _ = self.bridge.apply_car_page_interaction(
            page, "note", "input", "new text")
        speak = next(row for row in updated["rows"] if row.get("action") == "speak")
        self.assertIn("new text", speak["text"])

    def test_form_overlay_recomputes_rows_with_bridge_truncation(self):
        html = """<form>
            <label><input type="radio" name="plan" value="a" checked>A</label>
            <label><input type="radio" name="plan" value="b">B</label>
            <label>Note <textarea name="note">old</textarea></label></form>"""
        page = self.bridge.lavish_html_to_car_page(html)
        long_value = "n" * 300
        self.bridge._car_page_apply_form(page, {
            "inputs": {"note": long_value},
            "radios": {"plan": "b"},
        })
        page["rows"] = self.bridge._car_page_rows(page)

        note = next(block for block in page["blocks"]
                    if block["type"] == "input" and block["id"] == "note")
        radio = next(block for block in page["blocks"]
                     if block["type"] == "radio" and block["id"] == "plan")
        self.assertEqual(note["value"], long_value)
        self.assertEqual(
            [option["id"] for option in radio["options"] if option["selected"]],
            ["b"],
        )
        speak = next(row for row in page["rows"] if row.get("action") == "speak")
        self.assertLessEqual(len(speak["text"]), self.bridge.CAR_PAGE_ROW_TEXT_MAX)
        self.assertTrue(speak["text"].endswith("…"))
        selected = next(row for row in page["rows"] if row.get("option") == "b")
        self.assertIn("Selected", selected["text"])
        unselected = next(row for row in page["rows"] if row.get("option") == "a")
        self.assertNotIn("Selected", unselected.get("text", ""))

    def test_car_reserved_rows_cover_status_and_error_rows(self):
        self.assertEqual(self.bridge.CAR_PAGE_MAX_ROWS, 6)
        self.assertGreaterEqual(
            self.bridge.CAR_PAGE_CAR_RESERVE,
            self.bridge.CAR_PAGE_STATUS_RESERVE + self.bridge.CAR_PAGE_ERROR_RESERVE,
        )

    def test_fetch_reads_local_lavish_state_file(self):
        artefact = Path(self.tmp.name) / "page.html"
        artefact.write_text("<h1>Local page</h1>", encoding="utf-8")
        state = Path(self.tmp.name) / "state.json"
        state.write_text(json.dumps({"sessions": {
            "abc": {"key": "abc",
                    "url": "https://example.test:4387/session/abc",
                    "file": str(artefact)},
        }}), encoding="utf-8")
        with unittest.mock.patch.dict(
            os.environ, {"LAVISH_STATE_FILE": str(state)}):
            html = self.bridge.fetch_lavish_html(
                "https://example.test:4387/session/abc")
        self.assertEqual(html, "<h1>Local page</h1>")

    def test_post_lavish_prompt_queues_an_interaction_prompt(self):
        seen = {}

        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, *args):
                return b'{"status":"queued"}'

        def fake_urlopen(request, timeout=0):
            seen["url"] = request.full_url
            seen["body"] = json.loads(request.data.decode())
            seen["origin"] = request.get_header("Origin")
            return Response()

        with unittest.mock.patch.object(
            self.bridge.urllib.request, "urlopen", side_effect=fake_urlopen):
            result = self.bridge.post_lavish_prompt(
                "https://example.test:4387/session/abc",
                "Lavish page: Note = drive safely",
                element="note",
                label="Note",
            )
        self.assertEqual(result["status"], "queued")
        self.assertTrue(seen["url"].endswith("/api/abc/prompts"))
        # Lavish rejects a prompt POST without a same-origin Origin header.
        self.assertEqual(seen["origin"], "https://example.test:4387")
        prompt = seen["body"]["prompts"][0]
        self.assertEqual(prompt["tag"], "car-interaction")
        self.assertEqual(prompt["selector"], "#note")
        self.assertIn("drive safely", prompt["prompt"])

    def test_repeated_fields_and_buttons_keep_question_context_and_real_selectors(self):
        html = """<h1>Offene Fragen</h1>
        <form class="card q-card" data-lavish-question="q1">
          <div class="q-head"><span class="q-num">Q1</span>
            <h3>Erste Frage?</h3></div>
          <label class="option"><input type="radio" name="q1" value="A">A</label>
          <label class="note-label">Notiz (optional)
            <textarea name="note" rows="2"></textarea></label>
          <button class="primary" type="submit">Antwort vormerken</button>
        </form>
        <form class="card q-card" data-lavish-question="q2">
          <div class="q-head"><span class="q-num">Q2</span>
            <h3>Zweite Frage?</h3></div>
          <label class="option"><input type="radio" name="q2" value="A">A</label>
          <label class="note-label">Notiz (optional)
            <textarea name="note" rows="2"></textarea></label>
          <button class="primary" type="submit">Antwort vormerken</button>
        </form>"""
        url = "https://example.test:4387/session/abc"
        page = self.bridge.lavish_html_to_car_page(html, url)
        inputs = [b for b in page["blocks"] if b["type"] == "input"]
        self.assertEqual([b["id"] for b in inputs], ["note", "note-2"])
        self.assertEqual(inputs[1]["context"], "Zweite Frage?")
        self.assertIn('data-lavish-question="q2"', inputs[1]["selector"])
        self.assertIn('textarea[name="note"]', inputs[1]["selector"])

        buttons = [b for b in page["blocks"] if b["type"] == "buttons"]
        second_button = buttons[1]["items"][0]
        self.assertEqual(second_button["context"], "Zweite Frage?")
        self.assertIn('data-lavish-question="q2"', second_button["selector"])
        self.assertIn('button[type="submit"]', second_button["selector"])

        _, prompt, label = self.bridge.apply_car_page_interaction(
            page, "note-2", "input", "meine Antwort")
        self.assertIn("Zweite Frage?", prompt)
        self.assertIn("Notiz (optional)", prompt)
        self.assertIn("meine Antwort", prompt)
        self.assertIn("Zweite Frage?", label)

        _, prompt, label = self.bridge.apply_car_page_interaction(
            page, "button-2", "button")
        self.assertIn("Zweite Frage?", prompt)
        self.assertIn("Antwort vormerken", prompt)
        self.assertIn("Zweite Frage?", label)

        with unittest.mock.patch.object(
                self.bridge, "fetch_lavish_html", return_value=html), \
                unittest.mock.patch.object(
                    self.bridge, "post_lavish_prompt", return_value={}) as post:
            self.bridge.interact_with_car_page("ses_x", {
                "url": url, "element": "note-2", "action": "input", "value": "x",
            })
        selector = post.call_args.kwargs.get("selector")
        self.assertNotIn("#note-2", selector)
        self.assertIn('data-lavish-question="q2"', selector)

    def test_unidentified_repeated_fields_send_no_synthetic_selector(self):
        html = (
            "<form><textarea name=\"note\"></textarea></form>"
            "<form><textarea name=\"note\"></textarea></form>"
        )
        url = "https://example.test:4387/session/abc"
        page = self.bridge.lavish_html_to_car_page(html, url)
        inputs = [b for b in page["blocks"] if b["type"] == "input"]
        self.assertEqual([b.get("selector", "") for b in inputs], ["", ""])

        seen = {}

        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, *args):
                return b"{}"

        def fake_urlopen(request, timeout=0):
            seen["body"] = json.loads(request.data.decode())
            return Response()

        with unittest.mock.patch.object(
                self.bridge.urllib.request, "urlopen", side_effect=fake_urlopen):
            self.bridge.post_lavish_prompt(
                url, "Lavish page: Note = x", element="note-2",
                label="Note", selector="")
        prompt = seen["body"]["prompts"][0]
        self.assertNotIn("selector", prompt)

    def test_expired_artifact_fetch_raises_instead_of_returning_lavish_chrome(self):
        url = "https://example.test:4387/session/expiredprobe"
        wrapper = (
            '<html><body><iframe data-artifact-src="/artifacts/expiredprobe/index.html">'
            '</iframe><script>window.cfg={"initialArtifactLoadToken":"tok",'
            '"initialArtifactRevision":3}</script></body></html>'
        ).encode("utf-8")

        class Response:
            def __init__(self, body):
                self.body = body

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, limit=-1):
                return self.body if limit < 0 else self.body[:limit]

        calls = []

        def fake_urlopen(request, timeout=0):
            calls.append(request.full_url)
            if len(calls) == 1:
                return Response(wrapper)
            raise urllib.error.HTTPError(
                request.full_url, 409, "Conflict", {},
                io.BytesIO(b"Artifact load expired"))

        state_file = Path(self.tmp.name) / "missing-state.json"
        with unittest.mock.patch.dict(
                os.environ, {"LAVISH_STATE_FILE": str(state_file)}):
            with unittest.mock.patch.object(
                    self.bridge.urllib.request, "urlopen",
                    side_effect=fake_urlopen):
                with self.assertRaises(RuntimeError):
                    self.bridge.fetch_lavish_html(url)
        self.assertEqual(len(calls), 2)
        self.assertIn("artifact_load_token=tok", calls[1])

    def test_expired_artifact_body_raises_runtime_error(self):
        url = "https://example.test:4387/session/expiredbody"
        wrapper = (
            '<iframe data-artifact-src="/artifacts/expiredbody/index.html"></iframe>'
        ).encode("utf-8")

        class Response:
            def __init__(self, body):
                self.body = body

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, limit=-1):
                return self.body if limit < 0 else self.body[:limit]

        bodies = iter([wrapper, b"<h1>Artifact load expired</h1>"])

        def fake_urlopen(request, timeout=0):
            return Response(next(bodies))

        state_file = Path(self.tmp.name) / "missing-state.json"
        with unittest.mock.patch.dict(
                os.environ, {"LAVISH_STATE_FILE": str(state_file)}):
            with unittest.mock.patch.object(
                    self.bridge.urllib.request, "urlopen",
                    side_effect=fake_urlopen):
                with self.assertRaises(RuntimeError):
                    self.bridge.fetch_lavish_html(url)


class AudioHelpersTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()


    def test_pcm_to_wav_wraps_the_frames(self):
        pcm = b"\x01\x00\x02\x00"
        with wave.open(io.BytesIO(self.bridge.pcm_to_wav(pcm)), "rb") as wav:
            self.assertEqual(
                (wav.getnchannels(), wav.getsampwidth(), wav.getframerate()),
                (1, 2, 16000))
            self.assertEqual(wav.readframes(wav.getnframes()), pcm)

    def test_pcm_chunks_split_at_the_configured_seconds(self):
        with unittest.mock.patch.object(self.bridge, "AUDIO_CHUNK_SECONDS", 1):
            chunks = self.bridge.pcm_chunks(b"\x00\x00" * 40000)
        self.assertEqual([len(chunk) for chunk in chunks], [32000, 32000, 16000])

    def test_audio_pcm_reads_wav_and_rejects_other_formats(self):
        pcm = b"\x00\x00" * 100
        self.assertEqual(
            self.bridge.audio_pcm(self.bridge.pcm_to_wav(pcm), "audio/wav"), pcm)

        stereo = io.BytesIO()
        with wave.open(stereo, "wb") as wav:
            wav.setnchannels(2)
            wav.setsampwidth(2)
            wav.setframerate(16000)
            wav.writeframes(pcm)
        with self.assertRaises(ValueError):
            self.bridge.audio_pcm(stereo.getvalue(), "audio/wav")
        with self.assertRaises(ValueError):
            self.bridge.audio_pcm(b"\x00", "audio/l16")
        with self.assertRaises(ValueError):
            self.bridge.audio_pcm(b"\x00\x00", "audio/mpeg")

    def test_go_transcribe_reads_content_parts(self):
        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, *args):
                return json.dumps({"choices": [{"message": {"content": [
                    {"type": "text", "text": "Hallo "},
                    {"type": "text", "text": "Welt"},
                ]}}]}).encode()

        with unittest.mock.patch.object(
                self.bridge.urllib.request, "urlopen", return_value=Response()):
            status, text = self.bridge.go_transcribe(b"wav", "key", "ses_x")
        self.assertEqual((status, text), (200, "Hallo Welt"))

    def test_go_transcribe_strips_a_transcript_label(self):
        # The model sometimes answers "Transkript: ..." despite the instruction;
        # the label must not become part of the user's message.
        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, *args):
                return json.dumps(
                    {"choices": [{"message": {"content": "Transkript: Hallo Welt"}}]}).encode()

        with unittest.mock.patch.object(
                self.bridge.urllib.request, "urlopen", return_value=Response()):
            status, text = self.bridge.go_transcribe(b"wav", "key", "ses_x")
        self.assertEqual((status, text), (200, "Hallo Welt"))
        self.assertEqual(
            self.bridge.clean_transcript("Das Transkript: bleibt"),
            "Das Transkript: bleibt")
        self.assertEqual(
            self.bridge.clean_transcript("  TRANSCRIPTION:  Hallo  "), "Hallo")

    def test_go_transcribe_sends_audio_with_session_header(self):
        calls = []

        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, *args):
                return json.dumps(
                    {"choices": [{"message": {"content": "Hallo Welt"}}]}).encode()

        def fake_urlopen(request, timeout=0):
            calls.append(request)
            return Response()

        with unittest.mock.patch.object(
                self.bridge.urllib.request, "urlopen", side_effect=fake_urlopen):
            status, text = self.bridge.go_transcribe(b"RIFF", "sk-test", "ses_x")

        self.assertEqual((status, text), (200, "Hallo Welt"))
        request = calls[0]
        self.assertEqual(request.full_url, self.bridge.GO_INFERENCE_URL)
        self.assertEqual(request.get_header("Authorization"), "Bearer sk-test")
        self.assertEqual(request.get_header("X-opencode-session"), "ses_x")
        sent = json.loads(request.data.decode())
        self.assertEqual(sent["model"], self.bridge.AUDIO_MODEL)
        self.assertIn("Transkribiere", sent["messages"][0]["content"][0]["text"])
        audio = sent["messages"][0]["content"][1]["input_audio"]
        self.assertEqual(audio, {"data": base64.b64encode(b"RIFF").decode(),
                                 "format": "wav"})

    def test_go_transcribe_reports_http_error(self):
        def fake_urlopen(request, timeout=0):
            raise urllib.error.HTTPError(
                request.full_url, 429, "slow down", {},
                io.BytesIO(b'{"error":"rate limited"}'))

        with unittest.mock.patch.object(
                self.bridge.urllib.request, "urlopen", side_effect=fake_urlopen):
            status, text = self.bridge.go_transcribe(b"wav", "key", "ses_x")
        self.assertEqual(status, 502)
        self.assertIn("HTTP 429", text)
        self.assertIn("rate limited", text)

    def test_go_transcribe_reports_timeout(self):
        def fake_urlopen(request, timeout=0):
            raise TimeoutError("timed out")

        with unittest.mock.patch.object(
                self.bridge.urllib.request, "urlopen", side_effect=fake_urlopen):
            status, text = self.bridge.go_transcribe(b"wav", "key", "ses_x")
        self.assertEqual(status, 504)
        self.assertIn("timed out", text)

    def test_transcribe_pcm_sends_one_request_per_chunk(self):
        sent = []

        def fake(wav, key, session):
            sent.append(session)
            return 200, f"teil{len(sent)}"

        with unittest.mock.patch.dict(
                os.environ, {"OPENCODE_GO_API_KEY": "key"}), \
                unittest.mock.patch.object(self.bridge, "AUDIO_CHUNK_SECONDS", 1), \
                unittest.mock.patch.object(
                    self.bridge, "go_transcribe", side_effect=fake):
            status, text = self.bridge.transcribe_pcm(b"\x00\x00" * 40000, "ses_x")

        self.assertEqual(status, 200)
        self.assertEqual(sent, ["ses_x", "ses_x", "ses_x"])
        self.assertEqual(text, "teil1 teil2 teil3")

    def test_go_api_key_reads_the_auth_store(self):
        db = Path(self.tmp.name) / "auth.db"
        con = sqlite3.connect(db)
        try:
            con.execute(
                "create table credential (integration_id text, value text, active integer)")
            con.execute(
                "insert into credential values ('opencode-go', ?, 1)",
                (json.dumps({"type": "api", "key": "stored-key"}),))
            con.commit()
        finally:
            con.close()
        env = {k: v for k, v in os.environ.items() if k != "OPENCODE_GO_API_KEY"}
        with unittest.mock.patch.dict(os.environ, env, clear=True), \
                unittest.mock.patch.object(self.bridge, "GO_AUTH_DB", db), \
                unittest.mock.patch.object(self.bridge, "_GO_KEY", None):
            self.assertEqual(self.bridge.go_api_key(), "stored-key")

    def test_go_api_key_retries_after_a_missing_store(self):
        db = Path(self.tmp.name) / "auth.db"
        env = {k: v for k, v in os.environ.items() if k != "OPENCODE_GO_API_KEY"}
        with unittest.mock.patch.dict(os.environ, env, clear=True), \
                unittest.mock.patch.object(self.bridge, "GO_AUTH_DB", db), \
                unittest.mock.patch.object(self.bridge, "_GO_KEY", None):
            self.assertEqual(self.bridge.go_api_key(), "")
            con = sqlite3.connect(db)
            try:
                con.execute(
                    "create table credential "
                    "(integration_id text, value text, active integer)")
                con.execute(
                    "insert into credential values ('opencode-go', ?, 1)",
                    (json.dumps({"type": "api", "key": "later-key"}),))
                con.commit()
            finally:
                con.close()
            self.assertEqual(self.bridge.go_api_key(), "later-key")

HISTORY_WINDOW_FIXTURE = ROOT / "tests" / "fixtures" / "history_window.json"


class HistoryWindowFixtureTest(unittest.TestCase):
    """Window boundaries from fixed raw messages, shared with the Kotlin tests."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))
        self.fixture = json.loads(HISTORY_WINDOW_FIXTURE.read_text())

    def tearDown(self):
        self.tmp.cleanup()

    def test_fixture_matches_bridge_window_constants(self):
        self.assertEqual(self.fixture["window"], self.bridge.HISTORY_HASH_LIMIT)
        self.assertEqual(self.fixture["lookback"], self.bridge.HISTORY_HASH_LOOKBACK)
        self.assertEqual(self.fixture["fetch"], self.bridge.HISTORY_HASH_FETCH)

    def test_fixture_window_hashes_and_boundaries(self):
        for case in self.fixture["cases"]:
            window = self.bridge.HistoryWindow(case["raw"])
            self.assertEqual(case["windowHash"], window.window_hash(), case["name"])
            for boundary in case["boundaries"]:
                end = boundary["end"]
                start = max(0, end - self.fixture["window"])
                self.assertEqual(
                    boundary["hash"], window.range_hash(start, end),
                    (case["name"], end),
                )
                expected = end if boundary.get("match", True) else None
                self.assertEqual(
                    expected,
                    window.find_end(boundary["hash"], case["truncated"]),
                    (case["name"], end),
                )
            previous = case.get("previous")
            if previous:
                self.assertEqual(
                    previous["windowHash"],
                    self.bridge.HistoryWindow(previous["raw"]).window_hash(),
                    case["name"],
                )
                self.assertNotEqual(case["windowHash"], previous["windowHash"], case["name"])

    def test_fixture_delta_documents(self):
        for case in self.fixture["cases"]:
            window = self.bridge.HistoryWindow(case["raw"])
            for delta in case["deltas"]:
                truncated = delta.get("truncated", case["truncated"])
                document = window.delta(delta["after"], delta["limit"], truncated)
                self.assertEqual(delta["expected"], document, (case["name"], delta["after"]))


class BridgeHttpTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

        class QuietHandler(self.bridge.Handler):
            def log_message(self, fmt, *args):
                pass

        self.server = self.bridge.ThreadingHTTPServer(
            ("127.0.0.1", 0), QuietHandler, bridge=self.bridge)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def _get(self, path: str):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}{path}") as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _post(self, path: str, payload: dict):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}",
            data=json.dumps(payload).encode(),
            method="POST",
        )
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _delete(self, path: str):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}", method="DELETE")
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _post_raw(self, path: str, body: bytes, content_type: str):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}",
            data=body,
            headers={"Content-Type": content_type},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _turn_run(self, answer: str = "Hi"):
        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                user = {
                    "id": "msg_u", "type": "user", "time": {"created": 1000},
                    "payload": {"text": json.loads(cmd[-1])["text"]},
                }
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "payload": {"text": "voice"},
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": answer}]},
                {"id": "msg_idle", "type": "idle", "outcome": "succeeded",
                 "time": {"created": 2001}},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        return run

    def test_say_waits_and_returns_answer(self):
        self.bridge.set_channel("ses_x", {"channel": "car"})
        seen = []

        def run(cmd, **kwargs):
            seen.append((cmd, kwargs.get("timeout")))
            path = cmd[3]
            if path.endswith("/prompt"):
                user = {
                    "id": "msg_u", "type": "user",
                    "time": {"created": 1000},
                    "payload": {"text": json.loads(cmd[-1])["text"]},
                }
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "payload": {"text": "hello"},
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [
                     {"type": "reasoning", "text": "thinking"},
                     {"type": "text", "text": "Hi "},
                     {"type": "tool", "text": "tool output"},
                     {"type": "text", "text": "there"},
                 ]},
                {"id": "msg_idle", "type": "idle", "outcome": "succeeded",
                 "time": {"created": 2001}},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": "hello"})

        self.assertEqual(code, 200)
        self.assertEqual(body, {
            "accepted": True,
            "answer": "Hi there",
            "time": 2000,
            "user": {"id": "msg_u", "text": "hello", "time": 1000},
        })
        self.assertIn("/api/session/ses_x/prompt", seen[0][0])
        self.assertIn("[context card channel: car", json.loads(seen[0][0][-1])["text"])
        self.assertIn("hello", json.loads(seen[0][0][-1])["text"])
        self.assertEqual(seen[1][0][3], "/api/experimental/session/ses_x/wait")
        self.assertGreaterEqual(seen[1][1], 120)
        self.assertEqual(seen[2][0][3], "/api/session/ses_x/message?order=asc&limit=50")

    def test_say_while_turn_runs_steers_into_the_same_turn(self):
        self.bridge.set_turn("ses_x", {
            "id": "turn_1",
            "state": "pending",
            "created": 1,
            "user": {"text": "first", "time": 1000},
            "user_id": "msg_u",
        })
        prompts = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if not path.endswith("/prompt"):
                raise AssertionError(path)
            prompts.append(json.loads(cmd[-1])["text"])
            user = {"id": "msg_u2", "type": "user",
                    "time": {"created": 2000}, "text": "second"}
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": "second"})

        self.assertEqual(code, 202)
        self.assertTrue(body["pending"])
        self.assertEqual(body["turn"], "turn_1")
        # The accepted prompt is reported back so the client appends the right message.
        self.assertEqual(body["user"]["text"], "second")
        # Its opencode user message id is the inbox item id used to cancel the send.
        self.assertEqual(body["user_id"], "msg_u2")
        self.assertEqual(len(prompts), 1)
        self.assertIn("second", prompts[0])
        # The running turn keeps its first prompt; opencode owns the inbox.
        self.assertEqual(self.bridge.get_turn("ses_x")["user"]["text"], "first")

    def test_inbox_lists_pending_prompts(self):
        calls = []

        def fake_api(method, path, **kwargs):
            calls.append((method, path))
            return 200, {"data": [
                {"id": "msg_1", "type": "user", "payload": {"text": "one"},
                 "delivery": "steer"},
                {"id": "msg_2", "type": "user", "payload": {"text": "two"},
                 "delivery": "queue"},
                {"type": "user"},
                # Synthetic, compaction and move entries are not user prompts.
                {"id": "msg_3", "type": "synthetic",
                 "payload": {"text": "compacted summary"}},
                {"id": "msg_4", "type": "compaction"},
                # The internal context card never reaches the pending list.
                {"id": "msg_5", "type": "user",
                 "payload": {"text": "[context card channel: phone | rules: keep it short]"
                                     "\n\nreal prompt"}},
            ]}

        with unittest.mock.patch.object(self.bridge, "_api", side_effect=fake_api):
            code, body = self._get("/sessions/ses_x/inbox")

        self.assertEqual(code, 200)
        self.assertEqual(body, {"items": [
            {"id": "msg_1", "text": "one", "delivery": "steer"},
            {"id": "msg_2", "text": "two", "delivery": "queue"},
            {"id": "msg_5", "text": "real prompt", "delivery": "steer"},
        ]})
        self.assertEqual(calls, [("GET", "/api/session/ses_x/inbox")])

    def test_inbox_cancel_deletes_the_prompt(self):
        calls = []

        def fake_api(method, path, **kwargs):
            calls.append((method, path))
            return 204, {}

        with unittest.mock.patch.object(self.bridge, "_api", side_effect=fake_api):
            code, body = self._delete("/sessions/ses_x/inbox/msg_1")

        self.assertEqual(code, 200)
        self.assertEqual(body, {"cancelled": True})
        self.assertEqual(calls, [("DELETE", "/api/session/ses_x/inbox/msg_1")])

    def test_inbox_is_cached_briefly_and_cancel_invalidates_it(self):
        calls = []
        items = [{"id": "msg_1", "type": "user", "payload": {"text": "one"}}]

        def fake_api(method, path, **kwargs):
            calls.append((method, path))
            if method == "DELETE":
                items.clear()
                return 204, {}
            return 200, {"data": list(items)}

        with unittest.mock.patch.object(self.bridge, "_api", side_effect=fake_api):
            first = self._get("/sessions/ses_x/inbox")
            second = self._get("/sessions/ses_x/inbox")
            self.assertEqual(first, second)
            self.assertEqual(calls, [("GET", "/api/session/ses_x/inbox")])

            code, body = self._delete("/sessions/ses_x/inbox/msg_1")
            self.assertEqual(code, 200)
            self.assertEqual(body, {"cancelled": True})
            code, body = self._get("/sessions/ses_x/inbox")
            self.assertEqual(code, 200)
            self.assertEqual(body, {"items": []})
            self.assertEqual(
                calls,
                [
                    ("GET", "/api/session/ses_x/inbox"),
                    ("DELETE", "/api/session/ses_x/inbox/msg_1"),
                    ("GET", "/api/session/ses_x/inbox"),
                ],
            )

            self.bridge.INBOX_CACHE_TTL = 0
            self._get("/sessions/ses_x/inbox")
            self.assertEqual(len(calls), 4)

    def test_history_strips_context_card_from_user_text(self):
        history = {"data": [
            {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
             "content": [{"type": "text", "text": "Hi"}]},
            {"id": "msg_u", "type": "user", "time": {"created": 1000},
             "text": "[context card channel: car | inputs: microphone]\n\nhello"},
        ]}

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history")
        self.assertEqual(code, 200)
        self.assertEqual(body["messages"][0], {
            "role": "user", "text": "hello", "time": 1000, "id": "msg_u",
        })

    def test_turn_answer_does_not_fall_back_to_older_messages(self):
        raw = [
            {"id": "msg_idle_old", "type": "idle", "outcome": "failed",
             "time": {"created": 500}, "error": {"message": "old failure"}},
            {"id": "msg_u", "type": "user", "text": "hello"},
            {"id": "msg_a", "type": "assistant",
             "content": [{"type": "text", "text": "Fresh"}]},
        ]
        answer, failure, time = self.bridge.turn_answer(raw, None, "msg_u")
        self.assertEqual(answer, "Fresh")
        self.assertIsNone(failure)
        self.assertIsNone(time)

    def test_say_without_assistant_time_returns_zero(self):
        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                user = {"id": "msg_u", "type": "user", "text": "hello"}
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "payload": {"text": "hello"}},
                {"id": "msg_a", "type": "assistant",
                 "content": [{"type": "text", "text": "Hi"}]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": "hello"})
        self.assertEqual(code, 200)
        self.assertEqual(body, {
            "accepted": True,
            "answer": "Hi",
            "time": 0,
            "user": {"id": "msg_u", "text": "hello", "time": None},
        })

    def test_say_failed_turn_returns_non_200(self):
        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                user = {"id": "msg_u", "type": "user",
                        "time": {"created": 1000}, "text": "hello"}
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_idle", "type": "idle", "outcome": "failed",
                 "time": {"created": 2001},
                 "error": {"type": "APIError", "message": "model unavailable"}},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": "hello"})
        self.assertEqual(code, 502)
        self.assertFalse(body["accepted"])
        self.assertEqual(body["error"], "model unavailable")

    def test_long_turn_returns_pending_then_answer_on_poll(self):
        self.bridge.TURN_GRACE = 0.1
        self.bridge.WAIT_RETRY = 0.01
        release = threading.Event()
        waits = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                user = {"id": "msg_u", "type": "user",
                        "time": {"created": 1000}, "text": "hello"}
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                waits.append(kwargs.get("timeout"))
                if len(waits) == 1:
                    raise subprocess.TimeoutExpired(cmd, kwargs.get("timeout") or 0)
                release.wait(5)
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "payload": {"text": "hello"},
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": "Hi there"}]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            started = time.monotonic()
            code, body = self._post("/sessions/ses_x/say", {"text": "hello"})
            elapsed = time.monotonic() - started

            self.assertEqual(code, 202)
            self.assertLess(elapsed, 2)
            self.assertTrue(body["accepted"])
            self.assertTrue(body["pending"])
            turn_id = body["turn"]
            self.assertEqual(body["user"], {"id": "msg_u", "text": "hello", "time": 1000})

            for _ in range(100):
                if len(waits) >= 2:
                    break
                time.sleep(0.01)
            self.assertGreaterEqual(len(waits), 2)
            self.assertGreaterEqual(waits[0], 120)

            code, pending = self._get(f"/sessions/ses_x/turn?turn={turn_id}")
            self.assertEqual(code, 202)
            self.assertTrue(pending["pending"])

            release.set()
            for _ in range(100):
                code, done = self._get(f"/sessions/ses_x/turn?turn={turn_id}")
                if code == 200:
                    break
                time.sleep(0.02)
            self.assertEqual(code, 200)
            self.assertEqual(done["answer"], "Hi there")
            self.assertEqual(done["time"], 2000)
            self.assertEqual(done["user"], {"id": "msg_u", "text": "hello", "time": 1000})

    def test_pending_turn_streams_partial_text_parts_only(self):
        self.bridge.TURN_GRACE = 0.05
        self.bridge.PARTIAL_POLL = 0.02
        self.bridge.WAIT_RETRY = 0.01
        release = threading.Event()
        stage = {"text": "First "}
        user = {
            "id": "msg_u", "type": "user",
            "time": {"created": 1000},
            "payload": {"text": "hello"},
        }

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                release.wait(5)
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                user,
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [
                     {"type": "reasoning", "text": "secret reasoning"},
                     {"type": "text", "text": stage["text"]},
                     {"type": "tool", "text": "tool output"},
                 ]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": "hello"})
            self.assertEqual(code, 202)
            self.assertTrue(body["pending"])
            self.assertIsInstance(body["partial"], str)
            turn_id = body["turn"]

            pending = {}
            for _ in range(100):
                code, pending = self._get(f"/sessions/ses_x/turn?turn={turn_id}")
                self.assertEqual(code, 202)
                if pending["partial"] == "First ":
                    break
                time.sleep(0.02)
            self.assertEqual(pending["partial"], "First ")
            self.assertNotIn("secret reasoning", json.dumps(pending))
            self.assertNotIn("tool output", json.dumps(pending))

            stage["text"] = "First and second"
            for _ in range(100):
                code, pending = self._get(f"/sessions/ses_x/turn?turn={turn_id}")
                if pending.get("partial") == "First and second":
                    break
                time.sleep(0.02)
            self.assertEqual(pending["partial"], "First and second")

            writes = []
            real_write = self.bridge._write_turn

            def counted(sid, turn):
                writes.append(turn.get("partial"))
                real_write(sid, turn)

            with unittest.mock.patch.object(self.bridge, "_write_turn", side_effect=counted):
                time.sleep(0.15)
            self.assertEqual(writes, [])

            release.set()
            for _ in range(200):
                code, done = self._get(f"/sessions/ses_x/turn?turn={turn_id}")
                if code == 200:
                    break
                time.sleep(0.02)
            self.assertEqual(code, 200)
            self.assertEqual(done["answer"], "First and second")
            self.assertEqual(done["time"], 2000)
            self.assertNotIn("partial", done)

    def test_pending_turn_resumes_after_bridge_restart(self):
        self.bridge.set_turn("ses_x", {
            "id": "turn_1",
            "state": "pending",
            "created": 1,
            "user": {"text": "hello", "time": 1000},
        })

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "payload": {"text": "hello"},
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": "Recovered"}]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._get("/sessions/ses_x/turn/turn_1")
            self.assertEqual(code, 202)
            for _ in range(100):
                code, done = self._get("/sessions/ses_x/turn?turn=turn_1")
                if code == 200:
                    break
                time.sleep(0.02)
        self.assertEqual(code, 200)
        self.assertEqual(done["answer"], "Recovered")

    def test_finished_turn_stays_pollable_after_a_newer_turn_starts(self):
        self.bridge.set_turn("ses_x", {
            "id": "turn_1",
            "state": "done",
            "created": 1,
            "user": {"text": "first", "time": 1000},
            "answer": "first answer",
            "time": 2000,
        })
        self.bridge.set_turn("ses_x", {
            "id": "turn_2",
            "state": "pending",
            "created": 2,
            "user": {"text": "second", "time": 3000},
        })

        code, done = self._get("/sessions/ses_x/turn?turn=turn_1")

        self.assertEqual(code, 200)
        self.assertEqual(done["answer"], "first answer")
        self.assertEqual(done["user"], {"text": "first", "time": 1000})
        self.assertEqual(self.bridge.get_turn("ses_x")["id"], "turn_2")
        code, _ = self._get("/sessions/ses_x/turn?turn=turn_missing")
        self.assertEqual(code, 404)

    def test_pending_turn_response_carries_latest_activity(self):
        self.bridge.TURN_GRACE = 0.05
        self.bridge.PARTIAL_POLL = 0.02
        self.bridge.WAIT_RETRY = 0.01
        release = threading.Event()
        stage = {"part": {
            "type": "tool", "name": "shell",
            "state": {"status": "running", "input": {"command": "sleep 5"},
                      "content": [{"type": "text", "text": "secret tool output"}]},
        }}
        user = {"id": "msg_u", "type": "user", "time": {"created": 1000},
                "text": "hello"}

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                release.wait(5)
                return subprocess.CompletedProcess(cmd, 0, "", "")
            assistant = {
                "id": "msg_a", "type": "assistant",
                "time": {"created": 2000},
                "content": [
                    {"type": "reasoning", "text": "secret reasoning"},
                    stage["part"],
                    {"type": "text", "text": "Done"},
                ],
            }
            data = [assistant, user] if "order=desc" in path else [user, assistant]
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": data}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": "hello"})
            self.assertEqual(code, 202)
            turn_id = body["turn"]

            pending = {}
            for _ in range(100):
                code, pending = self._get(
                    f"/sessions/ses_x/turn?turn={turn_id}")
                self.assertEqual(code, 202)
                if pending.get("activity"):
                    break
                time.sleep(0.02)
            self.assertEqual(pending["activity"], {
                "tool": "shell",
                "label": "Shell",
                "status": "running",
                "input": "sleep 5",
            })
            self.assertNotIn("secret", json.dumps(pending))

            stage["part"] = {
                "type": "tool", "name": "execute",
                "state": {"status": "error", "input": {"code": "1/0"},
                          "error": {"message": "secret error"}},
            }
            for _ in range(100):
                code, pending = self._get(
                    f"/sessions/ses_x/turn?turn={turn_id}")
                if pending.get("activity", {}).get("tool") == "execute":
                    break
                time.sleep(0.02)
            self.assertEqual(pending["activity"]["label"], "Execute")
            self.assertEqual(pending["activity"]["status"], "error")
            self.assertNotIn("secret", json.dumps(pending))

            release.set()
            for _ in range(100):
                code, done = self._get(f"/sessions/ses_x/turn?turn={turn_id}")
                if code == 200:
                    break
                time.sleep(0.02)
            self.assertEqual(code, 200)
            self.assertNotIn("activity", done)

    def test_history_message_carries_last_activity_without_output(self):
        history = {"data": [
            {"id": "msg_idle", "type": "idle", "outcome": "succeeded",
             "time": {"created": 3000}},
            {"id": "msg_a2", "type": "assistant", "time": {"created": 2000},
             "content": [
                 {"type": "tool", "name": "read",
                  "state": {"status": "completed", "input": {"path": "bridge.py"},
                            "content": [{"type": "text",
                                         "text": "secret file output"}]}},
                 {"type": "text", "text": "Done"},
             ]},
            {"id": "msg_a1", "type": "assistant", "time": {"created": 1500},
             "content": [
                 {"type": "reasoning", "text": "secret thinking"},
                 {"type": "tool", "name": "shell",
                  "state": {"status": "completed",
                            "input": {"command": "ls"}}},
             ]},
            {"id": "msg_u", "type": "user", "text": "go",
             "time": {"created": 1000}},
        ]}

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history")

        self.assertEqual(code, 200)
        self.assertEqual(body["messages"][1], {
            "role": "assistant", "text": "Done", "time": 2000, "id": "msg_a2",
            "activity": {
                "tool": "read",
                "label": "Read",
                "status": "completed",
                "input": "bridge.py",
            },
        })
        self.assertNotIn("secret", json.dumps(body))

    def test_broken_pipe_is_quiet(self):
        handler = object.__new__(self.bridge.Handler)
        handler.send_response = lambda code: None
        handler.send_header = lambda name, value: None
        handler.end_headers = lambda: None

        class BrokenWriter:
            def write(self, data):
                raise BrokenPipeError()

        handler.wfile = BrokenWriter()
        handler._send(200, {"ok": True})

        buf = io.StringIO()
        with contextlib.redirect_stderr(buf):
            try:
                raise BrokenPipeError()
            except BrokenPipeError:
                self.server.handle_error(None, ("127.0.0.1", 0))
        self.assertEqual(buf.getvalue(), "")

    def test_history_returns_latest_turns_oldest_first(self):
        history = {"data": [
            {"id": "msg_a", "type": "assistant", "agent": "general",
             "time": {"created": 2000},
             "content": [
                 {"type": "reasoning", "text": "thinking"},
                 {"type": "tool", "text": "tool output"},
                 {"type": "text", "text": "Hi "},
                 {"type": "text", "text": "there"},
             ]},
            {"id": "msg_u", "type": "user", "text": "hello", "time": {"created": 1000}},
        ]}
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history")
        self.assertEqual(code, 200)
        self.assertEqual(body, {"messages": [
            {"role": "user", "text": "hello", "time": 1000, "id": "msg_u"},
            {"role": "assistant", "text": "Hi there", "time": 2000,
             "agent": "general", "id": "msg_a"},
        ]})
        self.assertEqual(seen[-1][-1], "/api/session/ses_x/message?order=desc&limit=200")

    def test_history_requests_stay_within_opencode_message_limit(self):
        messages = [
            {"id": f"msg_{index}", "type": "user",
             "payload": {"text": f"message {index}"},
             "time": {"created": 1000 + index}}
            for index in range(300)
        ]
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            limit = int(path.split("limit=")[1].split("&")[0])
            if limit > self.bridge.OPENCODE_MESSAGE_LIMIT_MAX:
                return subprocess.CompletedProcess(
                    cmd, 1,
                    '{"_tag":"InvalidRequestError","message":"Expected a value less '
                    'than or equal to 200\\n  at [\\"limit\\"]","kind":"Query"}',
                    "HTTP 400 Bad Request\n")
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": list(reversed(messages[-limit:]))}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, history = self._get("/sessions/ses_x/history?limit=100")
            self.assertEqual(code, 200)
            self.assertEqual(len(history["messages"]), 100)
            self.assertEqual(history["messages"][-1]["text"], "message 299")

            code, first = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_one = first["hash"]

            code, first_load = self._get("/sessions/ses_x/history?limit=100&after=")
            self.assertEqual(code, 200)
            self.assertTrue(first_load["reset"])
            self.assertEqual(first_load["hash"], hash_one)

            code, unchanged = self._get(
                f"/sessions/ses_x/history?limit=100&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertFalse(unchanged["changed"])

        limits = [int(path.split("limit=")[1].split("&")[0]) for path in seen]
        self.assertTrue(limits)
        self.assertLessEqual(max(limits), 200)

    def test_history_omits_missing_assistant_agent(self):
        history = {"data": [
            {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
             "content": [{"type": "text", "text": "Hi"}]},
        ]}

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history")

        self.assertEqual(code, 200)
        self.assertEqual(body, {"messages": [
            {"role": "assistant", "text": "Hi", "time": 2000, "id": "msg_a"},
        ]})

    def test_history_unknown_session_returns_non_200(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 1,
                '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
                "HTTP 404 Not Found\n",
            )

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=5")
        self.assertEqual(code, 404)
        self.assertEqual(body["_tag"], "SessionNotFoundError")
        self.assertEqual(seen[-1][-1], "/api/session/ses_x/message?order=desc&limit=20")

    def test_history_merges_multi_step_answers_and_skips_blank_assistant_steps(self):
        history = {"data": [
            {"id": "msg_idle_2", "type": "idle", "outcome": "succeeded",
             "time": {"created": 4000}},
            {"id": "msg_a3", "type": "assistant", "agent": "general",
             "time": {"created": 3000},
             "content": [{"type": "text", "text": "done"}]},
            {"id": "msg_a2", "type": "assistant",
             "time": {"created": 2500},
             "content": [{"type": "tool", "text": "tool output"}]},
            {"id": "msg_a1", "type": "assistant",
             "time": {"created": 2200},
             "content": [
                 {"type": "reasoning", "text": "thinking"},
                 {"type": "text", "text": "Checking. "},
             ]},
            {"id": "msg_u2", "type": "user", "text": "second",
             "time": {"created": 2000}},
            {"id": "msg_idle_1", "type": "idle", "outcome": "succeeded",
             "time": {"created": 1500}},
            {"id": "msg_a_old", "type": "assistant",
             "time": {"created": 1200},
             "content": [{"type": "text", "text": "first answer"}]},
            {"id": "msg_u1", "type": "user", "text": "first",
             "time": {"created": 1000}},
        ]}

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=10")

        self.assertEqual(code, 200)
        self.assertEqual(body["messages"], [
            {"role": "user", "text": "first", "time": 1000, "id": "msg_u1"},
            {"role": "assistant", "text": "first answer", "time": 1200,
             "id": "msg_a_old"},
            {"role": "user", "text": "second", "time": 2000, "id": "msg_u2"},
            {"role": "assistant", "text": "Checking. done", "time": 3000,
             "agent": "general", "id": "msg_a1"},
        ])

    def test_history_overfetches_bounded_raw_window_for_visible_limit(self):
        turns = []
        for index in range(20):
            base = index * 10
            turns.append(
                {"type": "user", "text": f"q{index}", "time": {"created": base}})
            turns.append(
                {"type": "assistant", "time": {"created": base + 1},
                 "content": [{"type": "reasoning", "text": "hidden"}]})
            turns.append(
                {"type": "assistant", "time": {"created": base + 2},
                 "content": [{"type": "text", "text": f"a{index}-1 "}]})
            turns.append(
                {"type": "assistant", "time": {"created": base + 3},
                 "content": [{"type": "tool", "text": "tool"}]})
            turns.append(
                {"type": "assistant", "time": {"created": base + 4},
                 "content": [{"type": "text", "text": f"a{index}-2"}]})
            turns.append(
                {"type": "idle", "outcome": "succeeded", "time": {"created": base + 5}})
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            limit = int(path.split("limit=")[1])
            newest = list(reversed(turns))[:limit]
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": newest}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=10")

        self.assertEqual(code, 200)
        self.assertEqual(seen, ["/api/session/ses_x/message?order=desc&limit=40"])
        self.assertEqual(len(body["messages"]), 10)
        self.assertEqual(body["messages"][0],
                         {"role": "user", "text": "q15", "time": 150})
        self.assertEqual(body["messages"][-1],
                         {"role": "assistant", "text": "a19-1 a19-2", "time": 194})

    def test_history_grows_window_to_keep_a_long_multi_step_answer_complete(self):
        turns = [
            {"type": "user", "text": "older", "time": {"created": 10}},
            {"type": "assistant", "time": {"created": 11},
             "content": [{"type": "text", "text": "older answer"}]},
            {"type": "idle", "outcome": "succeeded", "time": {"created": 12}},
            {"type": "user", "text": "latest", "time": {"created": 100}},
        ]
        for step in range(45):
            turns.append({
                "type": "assistant",
                "time": {"created": 101 + step},
                "content": [{"type": "text", "text": f"{step},"}],
            })
        turns.append({"type": "idle", "outcome": "succeeded",
                      "time": {"created": 200}})
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            limit = int(path.split("limit=")[1])
            newest = list(reversed(turns))[:limit]
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": newest}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=2")

        self.assertEqual(code, 200)
        self.assertEqual(seen, [
            "/api/session/ses_x/message?order=desc&limit=20",
            "/api/session/ses_x/message?order=desc&limit=40",
            "/api/session/ses_x/message?order=desc&limit=80",
        ])
        self.assertEqual([m["role"] for m in body["messages"]], ["user", "assistant"])
        self.assertEqual(body["messages"][0]["text"], "latest")
        self.assertEqual(body["messages"][1]["text"],
                         "".join(f"{step}," for step in range(45)))

    def test_history_before_pages_backwards_through_opencode_cursor(self):
        raw = []
        for index in range(15):
            raw.append({"id": f"u{index}", "type": "user",
                        "text": f"q{index}",
                        "time": {"created": 1000 + index * 10}})
            raw.append({"id": f"a{index}", "type": "assistant",
                        "content": [{"type": "text", "text": f"a{index}"}],
                        "time": {"created": 1001 + index * 10}})
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            query = parse_qs(urlparse(path).query)
            limit = int(query["limit"][0])
            cursor = query.get("cursor", [None])[0]
            offset = int(cursor[1:]) if cursor else 0
            remaining = raw[:len(raw) - offset] if offset else raw
            page = list(reversed(remaining[-limit:]))
            next_offset = offset + len(page)
            next_cursor = f"c{next_offset}" if next_offset < len(raw) else None
            body = {"data": page, "cursor": {"next": next_cursor}}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(body), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history?limit=2&before=")
            code2, second = self._get(
                f"/sessions/ses_x/history?limit=2&before={first['next']}")

        expected = []
        for index in range(15):
            expected.extend([
                {"role": "user", "text": f"q{index}", "time": 1000 + index * 10,
                 "id": f"u{index}"},
                {"role": "assistant", "text": f"a{index}",
                 "time": 1001 + index * 10, "id": f"a{index}"},
            ])
        self.assertEqual(code, 200)
        self.assertEqual(code2, 200)
        self.assertEqual(set(first.keys()), {"messages", "next", "has_more"})
        self.assertEqual(first["next"], "c20")
        self.assertTrue(first["has_more"])
        self.assertEqual(second["next"], None)
        self.assertFalse(second["has_more"])
        self.assertEqual(second["messages"] + first["messages"], expected)
        keys = [f"{m['role']}|{m['time']}" for m in
                second["messages"] + first["messages"]]
        self.assertEqual(len(keys), len(set(keys)))
        self.assertEqual(seen, [
            "/api/session/ses_x/message?order=desc&limit=20",
            "/api/session/ses_x/message?limit=20&cursor=c20",
        ])

    def test_history_before_joins_assistant_turn_across_raw_page_boundary(self):
        raw = [
            {"id": "u0", "type": "user", "text": "old q",
             "time": {"created": 1000}},
            {"id": "a0", "type": "assistant",
             "content": [{"type": "text", "text": "old a"}],
             "time": {"created": 1001}},
            {"id": "i0", "type": "idle", "outcome": "succeeded",
             "time": {"created": 1002}},
            {"id": "u1", "type": "user", "text": "long q",
             "time": {"created": 2000}},
        ]
        for step in range(21):
            raw.append({
                "id": f"a1_{step}", "type": "assistant",
                "content": [{"type": "text", "text": f"{step},"}],
                "time": {"created": 2001 + step},
            })
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            query = parse_qs(urlparse(path).query)
            limit = int(query["limit"][0])
            cursor = query.get("cursor", [None])[0]
            offset = int(cursor[1:]) if cursor else 0
            remaining = raw[:len(raw) - offset] if offset else raw
            page = list(reversed(remaining[-limit:]))
            next_offset = offset + len(page)
            next_cursor = f"c{next_offset}" if next_offset < len(raw) else None
            body = {"data": page, "cursor": {"next": next_cursor}}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(body), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=2&before=")

        self.assertEqual(code, 200)
        self.assertEqual(body["next"], None)
        self.assertFalse(body["has_more"])
        self.assertEqual(body["messages"], [
            {"role": "user", "text": "old q", "time": 1000, "id": "u0"},
            {"role": "assistant", "text": "old a", "time": 1001, "id": "a0"},
            {"role": "user", "text": "long q", "time": 2000, "id": "u1"},
            {"role": "assistant",
             "text": "".join(f"{step}," for step in range(21)),
             "time": 2021, "id": "a1_0"},
        ])
        self.assertEqual(seen, [
            "/api/session/ses_x/message?order=desc&limit=20",
            "/api/session/ses_x/message?limit=20&cursor=c20",
        ])

    def test_history_before_keeps_long_answer_whole_across_returned_pages(self):
        raw = []
        expected = []
        for index in range(12):
            time = 1000 + index * 10
            raw.append({"id": f"u{index}", "type": "user", "text": f"q{index}",
                        "time": {"created": time}})
            raw.append({"id": f"a{index}", "type": "assistant",
                        "content": [{"type": "text", "text": f"a{index}"}],
                        "time": {"created": time + 1}})
            expected.extend([
                {"role": "user", "text": f"q{index}", "time": time,
                 "id": f"u{index}"},
                {"role": "assistant", "text": f"a{index}", "time": time + 1,
                 "id": f"a{index}"},
            ])
        raw.append({"id": "u_long", "type": "user", "text": "long q",
                    "time": {"created": 2000}})
        expected.append({"role": "user", "text": "long q", "time": 2000,
                         "id": "u_long"})
        for step in range(25):
            raw.append({
                "id": f"a_long_{step}", "type": "assistant",
                "content": [{"type": "text", "text": f"{step},"}],
                "time": {"created": 2001 + step},
            })
        expected.append({
            "role": "assistant",
            "text": "".join(f"{step}," for step in range(25)),
            "time": 2025,
            "id": "a_long_0",
        })
        raw.append({"id": "u_new", "type": "user", "text": "new q",
                    "time": {"created": 3000}})
        raw.append({"id": "a_new", "type": "assistant",
                    "content": [{"type": "text", "text": "new a"}],
                    "time": {"created": 3001}})
        expected.extend([
            {"role": "user", "text": "new q", "time": 3000, "id": "u_new"},
            {"role": "assistant", "text": "new a", "time": 3001, "id": "a_new"},
        ])

        def run(cmd, **kwargs):
            path = cmd[3]
            query = parse_qs(urlparse(path).query)
            limit = int(query["limit"][0])
            cursor = query.get("cursor", [None])[0]
            offset = int(cursor[1:]) if cursor else 0
            remaining = raw[:len(raw) - offset] if offset else raw
            page = list(reversed(remaining[-limit:]))
            next_offset = offset + len(page)
            next_cursor = f"c{next_offset}" if next_offset < len(raw) else None
            body = {"data": page, "cursor": {"next": next_cursor}}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(body), "")

        pages = []
        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            cursor = ""
            for _ in range(10):
                code, body = self._get(
                    f"/sessions/ses_x/history?limit=2&before={cursor}")
                self.assertEqual(code, 200)
                pages.append(body)
                if body["next"] is None:
                    self.assertFalse(body["has_more"])
                    break
                self.assertTrue(body["has_more"])
                cursor = body["next"]
        self.assertEqual(len(pages), 2)
        self.assertEqual(pages[-1]["messages"] + pages[-2]["messages"], expected)
        long_turns = [turn for page in pages for turn in page["messages"]
                      if turn["role"] == "assistant" and turn["text"].startswith("0,")]
        self.assertEqual(len(long_turns), 1)
        self.assertEqual(long_turns[0]["text"],
                         "".join(f"{step}," for step in range(25)))

    def test_history_before_dedupes_overlapping_pages_and_caps_raw_limit(self):
        raw = [
            {"id": f"u{index}", "type": "user", "text": f"q{index}",
             "time": {"created": 1000 + index}}
            for index in range(25)
        ]
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            query = parse_qs(urlparse(path).query)
            limit = int(query["limit"][0])
            self.assertLessEqual(limit, 200)
            cursor = query.get("cursor", [None])[0]
            if cursor is None:
                page = list(reversed(raw[10:25]))
                next_cursor = "older"
            else:
                page = list(reversed(raw[0:13]))
                next_cursor = None
            body = {"data": page, "cursor": {"next": next_cursor}}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(body), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=1000&before=")

        self.assertEqual(code, 200)
        self.assertLessEqual(self.bridge.HISTORY_RAW_MAX, 200)
        self.assertEqual(len(body["messages"]), 25)
        self.assertEqual([m["text"] for m in body["messages"]],
                         [f"q{index}" for index in range(25)])
        self.assertEqual(body["next"], None)
        self.assertFalse(body["has_more"])
        self.assertEqual(seen, [
            "/api/session/ses_x/message?order=desc&limit=200",
            "/api/session/ses_x/message?limit=200&cursor=older",
        ])

    def test_history_before_passes_through_invalid_cursor_error(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd[3])
            return subprocess.CompletedProcess(
                cmd, 1,
                '{"_tag":"InvalidCursorError","message":"Invalid cursor"}',
                "HTTP 400 Bad Request\n",
            )

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history?limit=2&before=bad")

        self.assertEqual(code, 400)
        self.assertEqual(body["_tag"], "InvalidCursorError")
        self.assertEqual(seen, [
            "/api/session/ses_x/message?limit=20&cursor=bad",
        ])

    def test_history_before_quotes_opaque_cursor(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd[3])
            body = {"data": [], "cursor": {"next": None}}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(body), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get(
                "/sessions/ses_x/history?limit=2&before=abc%2Bdef%3D")

        self.assertEqual(code, 200)
        self.assertEqual(body, {"messages": [], "next": None, "has_more": False})
        self.assertEqual(seen, [
            "/api/session/ses_x/message?limit=20&cursor=abc%2Bdef%3D",
        ])

    def test_history_hash_and_after_tail(self):
        messages = [
            {"id": "msg_u", "type": "user", "text": "hello",
             "time": {"created": 1000}},
        ]

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": list(reversed(messages))}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            self.assertIn("hash", first)
            hash_one = first["hash"]

            messages.append({
                "id": "msg_a", "type": "assistant",
                "content": [{"type": "text", "text": "New answer"}],
                "time": {"created": 2000},
            })
            code, second = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_two = second["hash"]
            self.assertNotEqual(hash_one, hash_two)

            code, tail = self._get(
                f"/sessions/ses_x/history?limit=100&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertTrue(tail["changed"])
            self.assertEqual(hash_two, tail["hash"])
            self.assertFalse(tail["reset"])
            self.assertEqual(tail["messages"], [
                {"role": "assistant", "text": "New answer", "time": 2000,
                 "id": "msg_a"},
            ])

            code, unchanged = self._get(
                f"/sessions/ses_x/history?limit=100&after={hash_two}")
            self.assertEqual(code, 200)
            self.assertFalse(unchanged["changed"])
            self.assertEqual(unchanged["messages"], [])

            code, window = self._get(
                "/sessions/ses_x/history?limit=1&after=unknown-hash")
            self.assertEqual(code, 200)
            self.assertTrue(window["changed"])
            self.assertTrue(window["reset"])
            self.assertEqual(window["messages"], [
                {"role": "assistant", "text": "New answer", "time": 2000,
                 "id": "msg_a"},
            ])

            code, legacy = self._get("/sessions/ses_x/history")
            self.assertEqual(code, 200)
            self.assertEqual(set(legacy.keys()), {"messages"})
            self.assertEqual(len(legacy["messages"]), 2)

            code, first_load = self._get("/sessions/ses_x/history?limit=100&after=")
            self.assertEqual(code, 200)
            self.assertTrue(first_load["changed"])
            self.assertTrue(first_load["reset"])
            self.assertEqual(hash_two, first_load["hash"])
            self.assertEqual(len(first_load["messages"]), 2)

            messages.append({
                "id": "msg_a2", "type": "assistant",
                "content": [{"type": "text", "text": "Later answer"}],
                "time": {"created": 3000},
            })
            code, limited = self._get(
                f"/sessions/ses_x/history?limit=1&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertTrue(limited["changed"])
            self.assertFalse(limited["reset"])
            self.assertEqual(limited["messages"], [
                {"role": "assistant", "text": "New answerLater answer", "time": 3000,
                 "id": "msg_a"},
            ])

            code, continuation = self._get(
                f"/sessions/ses_x/history?limit=100&after={hash_two}")
            self.assertEqual(code, 200)
            self.assertTrue(continuation["changed"])
            self.assertFalse(continuation["reset"])
            self.assertEqual(continuation["messages"], [
                {"role": "assistant", "text": "New answerLater answer", "time": 3000,
                 "id": "msg_a"},
            ])

            code, zero = self._get(
                f"/sessions/ses_x/history?limit=0&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertTrue(zero["changed"])
            self.assertFalse(zero["reset"])
            self.assertEqual(zero["messages"], [])

    def test_history_after_hash_returns_the_full_tail_without_skipping_messages(self):
        messages = [
            {"id": "msg_u", "type": "user", "payload": {"text": "old question"},
             "time": {"created": 1000}},
            {"id": "msg_a", "type": "assistant",
             "content": [{"type": "text", "text": "old answer"}],
             "time": {"created": 2000}},
        ]

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": list(reversed(messages))}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_one = first["hash"]

            for index in range(10):
                messages.append({
                    "id": f"msg_new_{index}", "type": "user",
                    "payload": {"text": f"new {index}"},
                    "time": {"created": 3000 + index},
                })
            code, tail = self._get(
                f"/sessions/ses_x/history?limit=3&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertTrue(tail["changed"])
            self.assertFalse(tail["reset"])
            self.assertEqual(tail["messages"], [
                {"role": "user", "text": f"new {index}", "time": 3000 + index,
                 "id": f"msg_new_{index}"}
                for index in range(10)
            ])

    def test_history_hash_matches_a_sliding_window_on_long_sessions(self):
        messages = [
            {"id": f"msg_{index}", "type": "user",
             "payload": {"text": f"message {index}"},
             "time": {"created": 1000 + index}}
            for index in range(2100)
        ]

        def run(cmd, **kwargs):
            path = cmd[3]
            limit = int(path.split("limit=")[1])
            return subprocess.CompletedProcess(
                cmd, 0,
                json.dumps({"data": list(reversed(messages[-limit:]))}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_one = first["hash"]

            messages.append({
                "id": "msg_2100", "type": "user",
                "payload": {"text": "message 2100"},
                "time": {"created": 3100},
            })
            code, second = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_two = second["hash"]
            self.assertNotEqual(hash_one, hash_two)

            code, tail = self._get(
                f"/sessions/ses_x/history?limit=100&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertTrue(tail["changed"])
            self.assertFalse(tail["reset"])
            self.assertEqual(tail["hash"], hash_two)
            self.assertEqual(tail["messages"], [
                {"role": "user", "text": "message 2100", "time": 3100,
                 "id": "msg_2100"},
            ])

            code, unchanged = self._get(
                f"/sessions/ses_x/history?limit=100&after={hash_two}")
            self.assertEqual(code, 200)
            self.assertFalse(unchanged["changed"])
            self.assertEqual(unchanged["messages"], [])

    def test_history_hash_miss_on_long_session_checks_boundaries_fast(self):
        messages = [
            {"id": f"msg_{index}", "type": "user",
             "payload": {"text": f"message {index}"},
             "time": {"created": 1000 + index}}
            for index in range(1200)
        ]

        def run(cmd, **kwargs):
            path = cmd[3]
            limit = int(path.split("limit=")[1])
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": list(reversed(messages[-limit:]))}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            old_hash = first["hash"]
            messages[1100]["payload"]["text"] = "changed in place"

            started = time.monotonic()
            code, after = self._get(
                f"/sessions/ses_x/history?limit=10&after={old_hash}")
            elapsed = time.monotonic() - started

        self.assertEqual(code, 200)
        self.assertTrue(after["changed"])
        self.assertTrue(after["reset"])
        self.assertEqual(len(after["messages"]), 10)
        self.assertLess(elapsed, 2.0)

    def test_history_hash_changes_when_assistant_message_updates_in_place(self):
        messages = [{
            "id": "msg_a", "type": "assistant",
            "time": {"created": 2000, "streamed": 2100},
            "content": [{"type": "text", "text": "Part"}],
        }]

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": list(reversed(messages))}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_one = first["hash"]

            messages[0]["content"] = [{"type": "text", "text": "Part done"}]
            messages[0]["time"]["completed"] = 2200
            code, second = self._get("/sessions/ses_x/history/hash")
            self.assertEqual(code, 200)
            hash_two = second["hash"]
            self.assertNotEqual(hash_one, hash_two)

            code, after = self._get(
                f"/sessions/ses_x/history?limit=10&after={hash_one}")
            self.assertEqual(code, 200)
            self.assertTrue(after["changed"])
            self.assertTrue(after["reset"])
            self.assertEqual(after["hash"], hash_two)
            self.assertEqual(after["messages"], [
                {"role": "assistant", "text": "Part done", "time": 2000,
                 "id": "msg_a"},
            ])

    def test_history_hash_unknown_session_returns_non_200(self):
        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 1,
                '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
                "HTTP 404 Not Found\n",
            )

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/history/hash")
        self.assertEqual(code, 404)

    def test_sessions_with_history_fetches_all_previews_concurrently(self):
        ids = ["ses_0", "ses_1", "ses_2", "ses_3"]
        barrier = threading.Barrier(len(ids), timeout=2.0)
        seen = []

        def run(cmd, **kwargs):
            path = cmd[3]
            seen.append(path)
            if path.split("?")[0] == "/api/session":
                sessions = {"data": [
                    {"id": sid, "title": sid, "agent": "general",
                     "time": {"updated": 1000 - index}}
                    for index, sid in enumerate(ids)
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")
            if path.startswith("/api/session/") and "/message?" in path:
                sid = path.split("/")[3]
                barrier.wait()
                messages = {"data": [
                    {"type": "assistant", "time": {"created": 200},
                     "content": [{"type": "text", "text": f"hi {sid}"}]},
                    {"type": "user", "text": f"q {sid}", "time": {"created": 100}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(messages), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions?limit=4&history=5")

        self.assertEqual(code, 200)
        self.assertEqual([s["id"] for s in body["sessions"]], ids)
        for sid, session in zip(ids, body["sessions"]):
            self.assertEqual(session["messages"], [
                {"role": "user", "text": f"q {sid}", "time": 100},
                {"role": "assistant", "text": f"hi {sid}", "time": 200},
            ])
        self.assertEqual(len(seen), 1 + len(ids))

    def test_blank_titles_are_derived_concurrently_and_cached(self):
        ids = ["ses_0", "ses_1", "ses_2", "ses_3"]
        barrier = threading.Barrier(len(ids), timeout=2.0)
        calls = []

        def run(cmd, **kwargs):
            path = cmd[3]
            calls.append(path)
            if path.split("?")[0] == "/api/session":
                sessions = {"data": [
                    {"id": sid, "title": "", "agent": "general",
                     "time": {"updated": 1000 - index}}
                    for index, sid in enumerate(ids)
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")
            if path.startswith("/api/session/") and "/message?" in path:
                sid = path.split("/")[3]
                barrier.wait()
                messages = {"data": [
                    {"type": "user", "text": f"Plan {sid}", "time": {"created": 100}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(messages), "")
            if cmd[2] == "GET" and path.startswith("/api/session/") and path.count("/") == 3:
                sid = path.split("/")[3]
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": {
                    "id": sid, "title": "", "agent": "general",
                    "time": {"updated": 1000}}}), "")
            if cmd[2] == "PATCH" and path.startswith("/api/session/"):
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": path.split("/")[3]}}), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions?limit=4")
            self.assertEqual(code, 200)
            self.assertEqual(
                [s["title"] for s in body["sessions"]],
                [f"Plan {sid}" for sid in ids],
            )
            calls.clear()
            code, body = self._get("/sessions?limit=4")
            self.assertEqual(code, 200)

        self.assertEqual([c.split("?")[0] for c in calls], ["/api/session"])
        self.assertEqual(
            [s["title"] for s in body["sessions"]],
            [f"Plan {sid}" for sid in ids],
        )

    def test_sessions_history_cache_reuses_until_session_updated_changes(self):
        updated = [1000]
        history_calls = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.split("?")[0] == "/api/session":
                sessions = {"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": updated[0]}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")
            if "/message?" in path:
                history_calls.append(path)
                messages = {"data": [
                    {"type": "user", "text": "hello", "time": {"created": 100}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(messages), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            first = self._get("/sessions?limit=1&history=5")
            second = self._get("/sessions?limit=1&history=5")
            updated[0] = 2000
            third = self._get("/sessions?limit=1&history=5")

        self.assertEqual(first, second)
        self.assertEqual(len(history_calls), 2)
        self.assertEqual(
            third[1]["sessions"][0]["messages"],
            [{"role": "user", "text": "hello", "time": 100}],
        )

    def test_deleting_a_session_drops_its_cached_preview(self):
        deleted = set()

        def run(cmd, **kwargs):
            args = cmd[2:]
            if args and args[0] == "GET" and args[1].split("?")[0] == "/api/session":
                sessions = {"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": 1000}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")
            if args[0] == "DELETE":
                deleted.add(args[1])
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            if "/message?" in args[1]:
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")
            raise AssertionError(f"unexpected opencode call: {args}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._get("/sessions?limit=1&history=5")
            self.assertEqual(code, 200)
            self.assertIn("ses_x", self.bridge._HISTORY_CACHE)
            code, _ = self._delete("/sessions/ses_x")
            self.assertEqual(code, 200)
            self.assertNotIn("ses_x", self.bridge._HISTORY_CACHE)
        self.assertEqual(deleted, {"/api/session/ses_x"})

    def test_sessions_rejects_non_numeric_history_limit(self):
        code, body = self._get("/sessions?history=many")
        self.assertEqual(code, 400)
        self.assertIn("history", body["error"])

    def test_slow_older_preview_cannot_overwrite_newer_cache_entry(self):
        updated = [1000]
        old_started = threading.Event()
        release_old = threading.Event()
        calls = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.split("?")[0] == "/api/session":
                sessions = {"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": updated[0]}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")
            if "/message?" in path:
                calls.append(path)
                if len(calls) == 1:
                    old_started.set()
                    release_old.wait(2.0)
                    text = "old"
                else:
                    text = "new"
                messages = {"data": [
                    {"type": "user", "text": text, "time": {"created": 100}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(messages), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            old_result = []
            old_thread = threading.Thread(
                target=lambda: old_result.append(self._get("/sessions?limit=1&history=5")))
            old_thread.start()
            self.assertTrue(old_started.wait(2.0))
            updated[0] = 2000
            code, body = self._get("/sessions?limit=1&history=5")
            self.assertEqual(code, 200)
            self.assertEqual(body["sessions"][0]["messages"][0]["text"], "new")
            release_old.set()
            old_thread.join(5.0)
            self.assertEqual(old_result[0][0], 200)

            # The newer entry is still cached, so a third read makes no history call.
            code, body = self._get("/sessions?limit=1&history=5")
            self.assertEqual(code, 200)
            self.assertEqual(body["sessions"][0]["messages"][0]["text"], "new")
            self.assertEqual(len(calls), 2)
            self.assertEqual(self.bridge._HISTORY_CACHE["ses_x"][0], (2000, 5))

    def test_invalidated_preview_is_not_repopulated_by_late_fetch(self):
        started = threading.Event()
        release = threading.Event()
        calls = []
        updated = 1000

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.split("?")[0] == "/api/session":
                sessions = {"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": updated}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")
            if "/message?" in path:
                calls.append(path)
                if len(calls) == 1:
                    started.set()
                    release.wait(2.0)
                messages = {"data": [
                    {"type": "user", "text": f"call {len(calls)}", "time": {"created": 100}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(messages), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            first = []
            thread = threading.Thread(
                target=lambda: first.append(self._get("/sessions?limit=1&history=5")))
            thread.start()
            self.assertTrue(started.wait(2.0))
            self.bridge._history_cache_invalidate("ses_x")
            release.set()
            thread.join(5.0)
            self.assertEqual(first[0][0], 200)
            self.assertNotIn("ses_x", self.bridge._HISTORY_CACHE)
            code, body = self._get("/sessions?limit=1&history=5")
            self.assertEqual(code, 200)
            self.assertEqual(body["sessions"][0]["messages"][0]["text"], "call 2")
            self.assertEqual(len(calls), 2)

    def test_missing_session_returns_non_200(self):
        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 1,
                '{"_tag":"SessionNotFoundError","message":"Session not found: ses_x"}',
                "HTTP 404 Not Found\n",
            )
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}/sessions/ses_x/say",
            data=json.dumps({"text": "hello"}).encode(),
            method="POST",
        )
        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            with self.assertRaises(urllib.error.HTTPError) as caught:
                urllib.request.urlopen(req)
        self.assertEqual(caught.exception.code, 404)

    def test_car_page_get_and_interaction_feed_the_lavish_agent(self):
        url = "https://example.test:4387/session/abc"
        code, body = self._post_json(
            "/sessions/ses_x/page", {"url": url, "title": "Plan"})
        self.assertEqual(code, 200)
        html = """<h1>Choose</h1><label><input type="radio" name="plan"
            value="a" checked>A</label><label><input type="radio" name="plan"
            value="b">B</label><label>Note <textarea name="note">hi</textarea></label>
            <button id="go">Send</button><table><tr><td>x</td></tr></table>"""
        with unittest.mock.patch.object(
                self.bridge, "fetch_lavish_html", return_value=html):
            code, page = self._get("/sessions/ses_x/car-page")
        self.assertEqual(code, 200)
        self.assertEqual(page["title"], "Plan")
        self.assertIn("table", page["fallback"])
        self.assertIn("phone_hint", page)

        with unittest.mock.patch.object(
                self.bridge, "fetch_lavish_html", return_value=html), \
                unittest.mock.patch.object(
                    self.bridge, "post_lavish_prompt", return_value={}) as prompt:
            code, updated = self._post_json(
                "/sessions/ses_x/page/interaction",
                {"element": "note", "action": "input", "value": "new text"},
            )
        self.assertEqual(code, 200)
        note = next(b for b in updated["blocks"] if b.get("id") == "note")
        self.assertEqual(note["value"], "new text")
        sent = prompt.call_args
        self.assertIn("new text", sent.args[1])
        self.assertEqual(sent.args[2], "note")

        form_html = """<form>
            <label><input type="radio" name="plan" value="a" checked>A</label>
            <label><input type="radio" name="plan" value="b">B</label>
            <label>Note <textarea name="note">old</textarea></label></form>"""
        with unittest.mock.patch.object(
                self.bridge, "fetch_lavish_html", return_value=form_html), \
                unittest.mock.patch.object(
                    self.bridge, "post_lavish_prompt", return_value={}):
            code, interacted = self._post_json(
                "/sessions/ses_x/page/interaction",
                {"element": "plan", "action": "select", "value": "b",
                 "inputs": {"note": "previous answer"}},
            )
        self.assertEqual(code, 200)
        note = next(b for b in interacted["blocks"] if b.get("id") == "note")
        self.assertEqual(note["value"], "previous answer")
        radio = next(b for b in interacted["blocks"] if b.get("type") == "radio")
        self.assertEqual(
            [o["id"] for o in radio["options"] if o["selected"]], ["b"])
        speak = next(r for r in interacted["rows"] if r.get("action") == "speak")
        self.assertIn("previous answer", speak["text"])
        option_b = next(r for r in interacted["rows"] if r.get("option") == "b")
        self.assertIn("Selected", option_b["text"])

        with unittest.mock.patch.object(
                self.bridge, "fetch_lavish_html", return_value=form_html):
            code, refreshed = self._post_json(
                "/sessions/ses_x/car-page",
                {"inputs": {"note": "x" * 300}, "radios": {"plan": "b"}},
            )
        self.assertEqual(code, 200)
        note = next(b for b in refreshed["blocks"] if b.get("id") == "note")
        self.assertEqual(note["value"], "x" * 300)
        radio = next(b for b in refreshed["blocks"] if b.get("type") == "radio")
        self.assertEqual(
            [o["id"] for o in radio["options"] if o["selected"]], ["b"])
        speak = next(r for r in refreshed["rows"] if r.get("action") == "speak")
        self.assertLessEqual(len(speak["text"]), self.bridge.CAR_PAGE_ROW_TEXT_MAX)
        self.assertTrue(speak["text"].endswith("…"))

        with unittest.mock.patch.object(
                self.bridge, "fetch_lavish_html", return_value=html):
            code, error = self._post_json(
                "/sessions/ses_x/page/interaction",
                {"element": "missing", "action": "button"},
            )
        self.assertEqual(code, 400)
        self.assertIn("error", error)

    def test_car_page_errors_are_clear(self):
        url = "not-a-lavish-url"
        code, _ = self._post_json("/sessions/ses_none/page", {"url": url})
        self.assertEqual(code, 400)
        code, body = self._get("/sessions/ses_none/car-page")
        self.assertEqual(code, 404)
        self.assertIn("error", body)
        code, body = self._post_json(
            "/sessions/ses_none/page/interaction",
            {"url": "ftp://example.test:4387/session/abc",
             "element": "x", "action": "button"},
        )
        self.assertEqual(code, 400)

    def _post_json(self, path, body):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}",
            data=json.dumps(body).encode(),
            method="POST",
        )
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _get_card(self, sid: str, accept_encoding: str | None = None):
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/sessions/{sid}/card")
        if accept_encoding is not None:
            req.add_header("Accept-Encoding", accept_encoding)
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, res.headers, res.read()
        except urllib.error.HTTPError as e:
            return e.code, e.headers, e.read()

    CARD = {
        "title": "Nightly run",
        "subtitle": "Yesterday",
        "questions": [{
            "id": "q1",
            "label": "Which run?",
            "recommended": "a",
            "options": [
                {"id": "a", "label": "Last night", "hint": "00:30"},
                {"id": "b", "label": "Previous"},
            ],
        }],
    }

    def test_card_round_trip(self):
        code, stored = self._post_json("/sessions/ses_x/card", self.CARD)
        self.assertEqual(code, 200)
        self.assertEqual(stored, self.CARD)
        code, headers, raw = self._get_card("ses_x")
        self.assertEqual(code, 200)
        self.assertIsNone(headers.get("Content-Encoding"))
        card = json.loads(raw)
        self.assertEqual(card, self.CARD)
        self.assertEqual(card["questions"][0]["id"], "q1")
        self.assertEqual([o["id"] for o in card["questions"][0]["options"]], ["a", "b"])

    def test_card_returns_gzip_when_asked(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        code, headers, raw = self._get_card("ses_x", "gzip")
        self.assertEqual(code, 200)
        self.assertEqual(headers.get("Content-Encoding"), "gzip")
        self.assertEqual(json.loads(gzip.decompress(raw)), self.CARD)

    def test_missing_card_returns_404(self):
        code, _, _ = self._get_card("ses_none")
        self.assertEqual(code, 404)

    def test_malformed_card_returns_400(self):
        code, _ = self._post_json("/sessions/ses_x/card", {"title": "no questions"})
        self.assertEqual(code, 400)
        code, _ = self._post_json("/sessions/ses_x/card", {"questions": "not a list"})
        self.assertEqual(code, 400)
        code, _ = self._post_json("/sessions/ses_x/card", ["not", "an", "object"])
        self.assertEqual(code, 400)

    def test_card_survives_bridge_restart(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        reloaded = _load_bridge(Path(self.tmp.name))
        self.assertEqual(reloaded.get_card("ses_x"), self.CARD)

    def _decision_cli(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            if cmd[3].endswith("/prompt"):
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "msg_u"}}), "")
            raise AssertionError(f"unexpected opencode call: {cmd}")

        patcher = unittest.mock.patch.object(
            self.bridge.subprocess, "run", side_effect=run)
        patcher.start()
        self.addCleanup(patcher.stop)
        return seen

    def test_decision_posts_prompt_with_context_card(self):
        self.bridge.set_channel("ses_x", {"channel": "car"})
        self._post_json("/sessions/ses_x/card", self.CARD)
        seen = self._decision_cli()

        code, body = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "q1", "option": "a", "end": False},
        )

        self.assertEqual(code, 200)
        self.assertEqual(len(seen), 1)
        self.assertIn("/api/session/ses_x/prompt", seen[0])
        text = json.loads(seen[0][-1])["text"]
        self.assertTrue(text.startswith("[context card channel: car"))
        self.assertIn("Decision: Which run?: Last night", text)
        self.assertEqual(body["answers"], {"q1": "a"})

    def test_repeated_decision_returns_200_without_prompt(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        seen = self._decision_cli()
        payload = {"question": "q1", "option": "a", "end": False}

        first, _ = self._post_json("/sessions/ses_x/decision", payload)
        second, _ = self._post_json("/sessions/ses_x/decision", payload)

        self.assertEqual(first, 200)
        self.assertEqual(second, 200)
        self.assertEqual(len(seen), 1)

    def test_conflicting_decision_returns_409_without_prompt(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        seen = self._decision_cli()

        first, _ = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "q1", "option": "a", "end": False},
        )
        conflict, _ = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "q1", "option": "b", "end": False},
        )

        self.assertEqual(first, 200)
        self.assertEqual(conflict, 409)
        self.assertEqual(len(seen), 1)

    def test_decision_with_end_closes_card(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        seen = self._decision_cli()

        code, _ = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "q1", "option": "a", "end": True},
        )
        card_code, _, _ = self._get_card("ses_x")
        later, _ = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "q1", "option": "b", "end": False},
        )

        self.assertEqual(code, 200)
        self.assertEqual(card_code, 404)
        self.assertEqual(later, 404)
        self.assertEqual(len(seen), 1)

    def test_decision_unknown_question_or_option_returns_400(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        seen = self._decision_cli()

        unknown_question, _ = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "nope", "option": "a", "end": False},
        )
        unknown_option, _ = self._post_json(
            "/sessions/ses_x/decision",
            {"question": "q1", "option": "nope", "end": False},
        )

        self.assertEqual(unknown_question, 400)
        self.assertEqual(unknown_option, 400)
        self.assertEqual(seen, [])

    def test_create_session_without_title_does_not_force_voice_session(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {"id": "ses_new"}}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions", {"channel": "phone"})

        self.assertEqual(code, 200)
        self.assertEqual(body, {"id": "ses_new"})
        payload = json.loads(seen[-1][-1])
        self.assertEqual(payload.get("title"), "")
        self.assertNotEqual(payload.get("title"), "Voice session")
        self.assertEqual(payload.get("agent"), "general")

    def test_create_session_keeps_explicit_title(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {"id": "ses_named"}}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._post("/sessions", {"title": "Treadmill question"})

        self.assertEqual(code, 200)
        self.assertEqual(json.loads(seen[-1][-1]).get("title"), "Treadmill question")

    def test_create_session_with_title_returns_it_from_list_immediately(self):
        patches = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "POST" and path == "/api/session":
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_named"}}), "")
            if cmd[2] == "PATCH":
                patches.append(cmd)
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            sessions = {"data": [
                {"id": "ses_named", "title": "", "agent": "general",
                 "time": {"updated": 100}},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions", {"title": "Treadmill question"})
            self.assertEqual(code, 200)
            self.assertEqual(body, {"id": "ses_named"})
            code, listing = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(listing["sessions"][0]["title"], "Treadmill question")
        self.assertEqual(patches, [])

    def test_say_writes_derived_title_back_for_blank_created_session(self):
        patches = []
        prompt_text = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "POST" and path == "/api/session":
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_new"}}), "")
            if cmd[2] == "PATCH":
                patches.append((path, json.loads(cmd[-1])))
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            if cmd[2] == "GET" and path == "/api/session/ses_new":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": {
                    "id": "ses_new", "title": "", "agent": "general",
                    "time": {"updated": 1000}}}), "")
            if path.endswith("/prompt"):
                text = json.loads(cmd[-1])["text"]
                prompt_text.append(text)
                user = {"id": "msg_u", "type": "user",
                        "time": {"created": 1000}, "text": text}
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "text": prompt_text[-1],
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": "Done"}]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._post("/sessions", {"channel": "phone"})
            self.assertEqual(code, 200)
            code, body = self._post(
                "/sessions/ses_new/say", {"text": "Plan the garden\nmore"})

        self.assertEqual(code, 200)
        self.assertEqual(body["answer"], "Done")
        self.assertEqual(patches, [
            ("/api/session/ses_new", {"title": "Plan the garden"}),
        ])

    def test_explicit_create_title_is_not_overwritten_by_first_say(self):
        patches = []
        prompt_text = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "POST" and path == "/api/session":
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_named"}}), "")
            if cmd[2] == "GET" and path.split("?")[0] == "/api/session":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "ses_named", "title": "", "agent": "general",
                     "time": {"updated": 100}},
                ]}), "")
            if cmd[2] == "PATCH":
                patches.append((path, json.loads(cmd[-1])))
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            if path.endswith("/prompt"):
                text = json.loads(cmd[-1])["text"]
                prompt_text.append(text)
                user = {"id": "msg_u", "type": "user",
                        "time": {"created": 1000}, "text": text}
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user", "text": prompt_text[-1],
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": "Done"}]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._post("/sessions", {"title": "Treadmill question"})
            self.assertEqual(code, 200)
            code, listing = self._get("/sessions")
            self.assertEqual(code, 200)
            self.assertEqual(listing["sessions"][0]["title"], "Treadmill question")
            code, _ = self._post(
                "/sessions/ses_named/say", {"text": "Another line"})
            self.assertEqual(code, 200)
            code, listing = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(listing["sessions"][0]["title"], "Treadmill question")
        self.assertEqual(patches, [])

    def test_say_does_not_overwrite_title_named_in_opencode(self):
        patches = []
        prompt_text = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "POST" and path == "/api/session":
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_renamed"}}), "")
            if cmd[2] == "GET" and path == "/api/session/ses_renamed":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": {
                    "id": "ses_renamed", "title": "Named in CLI",
                    "agent": "general", "time": {"updated": 100}}}), "")
            if cmd[2] == "PATCH":
                patches.append((path, json.loads(cmd[-1])))
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            if path.endswith("/prompt"):
                text = json.loads(cmd[-1])["text"]
                prompt_text.append(text)
                user = {"id": "msg_u", "type": "user",
                        "time": {"created": 1000}, "text": text}
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            if "/message?" in path:
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "msg_u", "type": "user", "text": prompt_text[-1],
                     "time": {"created": 1000}},
                    {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                     "content": [{"type": "text", "text": "Done"}]},
                ]}), "")
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                {"id": "ses_renamed", "title": "Named in CLI",
                 "agent": "general", "time": {"updated": 100}},
            ]}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._post("/sessions", {"channel": "phone"})
            self.assertEqual(code, 200)
            code, body = self._post(
                "/sessions/ses_renamed/say", {"text": "Plan the garden"})
            self.assertEqual(code, 200)
            code, listing = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(body["answer"], "Done")
        self.assertEqual(listing["sessions"][0]["title"], "Named in CLI")
        self.assertEqual(patches, [])

    def test_decision_first_writes_title_and_later_say_does_not_replace_it(self):
        self.bridge.set_card("ses_dec_new", {
            "title": "Choice",
            "questions": [{
                "id": "q1", "label": "Where to go",
                "options": [{"id": "a", "label": "Park"}],
            }],
        })
        patches = []
        prompt_text = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "POST" and path == "/api/session":
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_dec_new"}}), "")
            if cmd[2] == "GET" and path == "/api/session/ses_dec_new":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": {
                    "id": "ses_dec_new", "title": "", "agent": "decision",
                    "time": {"updated": 100}}}), "")
            if cmd[2] == "PATCH":
                patches.append((path, json.loads(cmd[-1])))
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            if path.endswith("/prompt"):
                text = json.loads(cmd[-1])["text"]
                prompt_text.append(text)
                user = {"id": f"msg_{len(prompt_text)}", "type": "user",
                        "time": {"created": 1000}, "text": text}
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            if "/message?" in path:
                messages = [
                    {"id": f"msg_{index}", "type": "user", "text": text,
                     "time": {"created": 1000 + index}}
                    for index, text in enumerate(prompt_text, 1)
                ]
                messages.append({
                    "id": "msg_a", "type": "assistant", "time": {"created": 3000},
                    "content": [{"type": "text", "text": "Done"}],
                })
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": messages}), "")
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, _ = self._post("/sessions", {"agent": "decision"})
            self.assertEqual(code, 200)
            code, _ = self._post_json("/sessions/ses_dec_new/decision", {
                "question": "q1", "option": "a", "end": False,
            })
            self.assertEqual(code, 200)
            code, body = self._post(
                "/sessions/ses_dec_new/say", {"text": "Second message"})
            self.assertEqual(code, 200)

        self.assertEqual(body["answer"], "Done")
        self.assertEqual(patches, [
            ("/api/session/ses_dec_new", {"title": "Decision: Where to go: Park"}),
        ])

    def test_title_state_prunes_against_full_session_list(self):
        self.bridge._title_state_set("ses_gone", pending=True)
        self.bridge._title_state_set("ses_beyond", pending=True)
        sessions = {"data": [
            {"id": "ses_shown", "title": "Shown", "agent": "general",
             "time": {"updated": 300}},
            {"id": "ses_beyond", "title": "Beyond", "agent": "general",
             "time": {"updated": 200}},
        ]}

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions?limit=1")

        self.assertEqual(code, 200)
        self.assertEqual([s["id"] for s in body["sessions"]], ["ses_shown"])
        self.assertNotIn("ses_gone", self.bridge._TITLE_STATE)
        self.assertIn("ses_beyond", self.bridge._TITLE_STATE)

    def test_create_session_sends_configured_location(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {"id": "ses_new"}}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions", {"channel": "phone"})

        self.assertEqual(code, 200)
        self.assertEqual(body, {"id": "ses_new"})
        self.assertEqual(
            json.loads(seen[-1][-1])["location"],
            {"directory": "/home/pi/code"},
        )

    def test_create_session_location_comes_from_environment(self):
        with unittest.mock.patch.dict(
            os.environ, {"AGENT_EVERYWHERE_SESSION_DIRECTORY": "/tmp/project"}
        ):
            bridge = _load_bridge(Path(self.tmp.name))
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {"id": "ses_env"}}), "")

        with unittest.mock.patch.object(bridge.subprocess, "run", side_effect=run):
            status, body = bridge.create_session("probe")

        self.assertEqual(status, 200)
        self.assertEqual(body["data"]["id"], "ses_env")
        self.assertEqual(
            json.loads(seen[-1][-1])["location"],
            {"directory": "/tmp/project"},
        )

    def test_create_session_blank_location_falls_back_to_default(self):
        for blank in ("", "   "):
            with self.subTest(value=blank):
                with unittest.mock.patch.dict(
                    os.environ, {"AGENT_EVERYWHERE_SESSION_DIRECTORY": blank}
                ):
                    bridge = _load_bridge(Path(self.tmp.name))
                seen = []

                def run(cmd, **kwargs):
                    seen.append(cmd)
                    return subprocess.CompletedProcess(
                        cmd, 0, json.dumps({"data": {"id": "ses_blank"}}), "")

                with unittest.mock.patch.object(bridge.subprocess, "run", side_effect=run):
                    status, _ = bridge.create_session("probe")

                self.assertEqual(status, 200)
                self.assertEqual(
                    json.loads(seen[-1][-1])["location"],
                    {"directory": "/home/pi/code"},
                )

    def test_sessions_lists_sessions_from_multiple_projects(self):
        sessions = {"data": [
            {"id": "ses_code", "title": "Code", "agent": "general",
             "projectID": "3f8b974c38c5baeef5dbd45311e29fa472d1b115",
             "location": {"directory": "/home/pi/code"},
             "time": {"updated": 300}},
            {"id": "ses_other", "title": "Other", "agent": "work",
             "projectID": "7053eaf980919d1f735f0afdc94257b3a36c2498",
             "location": {"directory": "/home/pi"},
             "time": {"updated": 200}},
        ]}
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(
            [s["id"] for s in body["sessions"]],
            ["ses_code", "ses_other"],
        )
        self.assertIn("/api/session", [cmd[3].split("?")[0] for cmd in seen])

    def test_sessions_keeps_blank_title_empty(self):
        sessions = {"data": [
            {"id": "ses_blank", "title": "", "agent": "general",
             "time": {"updated": 100}},
        ]}
        messages = {"data": []}

        def run(cmd, **kwargs):
            payload = messages if "/message" in cmd[-1] else sessions
            return subprocess.CompletedProcess(cmd, 0, json.dumps(payload), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        title = body["sessions"][0]["title"]
        self.assertEqual(title, "")
        self.assertNotEqual(title, "(untitled)")
        self.assertNotEqual(title, "Voice session")

    def test_sessions_derives_title_from_content_when_opencode_leaves_it_blank(self):
        sessions = {"data": [
            {"id": "ses_blank", "title": "", "agent": "general",
             "time": {"updated": 100}},
        ]}
        messages = {"data": [
            {"type": "user", "text": "[context card channel: phone]\n\nPlan the garden",
             "time": {"created": 100}},
        ]}

        def run(cmd, **kwargs):
            payload = messages if "/message" in cmd[-1] else sessions
            return subprocess.CompletedProcess(cmd, 0, json.dumps(payload), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(body["sessions"][0]["title"], "Plan the garden")

    def test_content_title_strips_context_card_first_line_and_truncates(self):
        long_line = "x" * 80
        turns = [
            {"role": "assistant", "text": "ignored"},
            {"role": "user", "text": "[context card channel: phone]\n\n   "},
            {"role": "user", "text": (
                "[context card channel: phone]\n\n  First   real line  \n"
                + long_line
            )},
        ]
        self.assertEqual(
            self.bridge.content_title(turns),
            ("First real line"[:60]).rstrip(),
        )
        self.assertEqual(
            self.bridge.content_title([
                {"role": "user", "text": "[context card channel: phone]\n\n" + long_line}
            ]),
            long_line[:60].rstrip(),
        )

    def test_sessions_patches_derived_title_and_does_not_repeat(self):
        sessions = {"data": [
            {"id": "ses_blank", "title": "", "agent": "general",
             "time": {"updated": 100}},
        ]}
        messages = {"data": [
            {"type": "user", "text": "[context card channel: phone]\n\nPlan the garden",
             "time": {"created": 100}},
        ]}
        patches = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "PATCH":
                patches.append((path, json.loads(cmd[-1])))
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_blank"}}), "")
            if cmd[2] == "GET" and path == "/api/session/ses_blank":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": {
                    "id": "ses_blank", "title": "", "agent": "general",
                    "time": {"updated": 100}}}), "")
            payload = messages if "/message" in path else sessions
            return subprocess.CompletedProcess(cmd, 0, json.dumps(payload), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions")
            code2, second = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(code2, 200)
        self.assertEqual(first["sessions"][0]["title"], "Plan the garden")
        self.assertEqual(second["sessions"][0]["title"], "Plan the garden")
        self.assertEqual(patches, [
            ("/api/session/ses_blank", {"title": "Plan the garden"}),
        ])

    def test_sessions_does_not_overwrite_a_named_title(self):
        sessions = {"data": [
            {"id": "ses_named", "title": "Named by user", "agent": "general",
             "time": {"updated": 100}},
        ]}

        def run(cmd, **kwargs):
            if cmd[2] == "PATCH":
                raise AssertionError("must not patch a named title")
            return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(body["sessions"][0]["title"], "Named by user")

    def test_sessions_treats_stored_generic_titles_as_blank(self):
        sessions = {"data": [
            {"id": "ses_voice", "title": "Voice session", "agent": "general",
             "time": {"updated": 200}},
            {"id": "ses_chat", "title": "  voice chat ", "agent": "general",
             "time": {"updated": 100}},
        ]}
        messages = {"data": [
            {"type": "user", "text": "Plan the garden", "time": {"created": 100}},
        ]}

        def run(cmd, **kwargs):
            payload = messages if "/message" in cmd[-1] else sessions
            return subprocess.CompletedProcess(cmd, 0, json.dumps(payload), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(
            [s["title"] for s in body["sessions"]],
            ["Plan the garden", "Plan the garden"],
        )

    def test_sessions_returns_kind_for_each_session(self):
        self.bridge.set_card("ses_dec", {"title": "Card", "questions": []})
        sessions = {"data": [
            {"id": "ses_dec", "title": "Card", "agent": "general",
             "time": {"updated": 500}},
            {"id": "ses_work", "title": "Work", "agent": "work",
             "time": {"updated": 400}},
            {"id": "ses_factory", "title": "Factory", "agent": "factory",
             "time": {"updated": 300}},
            {"id": "ses_unknown", "title": "Unknown", "agent": "explore",
             "time": {"updated": 200}},
            {"id": "ses_missing", "title": "Missing",
             "time": {"updated": 100}},
            {"id": "ses_run", "title": "Issue #76 factory run", "agent": None,
             "location": {"directory":
                 "/mnt/oc-storage/factory/agent-everywhere/76-phone-session-kind-icons"},
             "time": {"updated": 50}},
        ]}

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(
            {s["id"]: s["kind"] for s in body["sessions"]},
            {
                "ses_dec": "decision",
                "ses_work": "work",
                "ses_factory": "factory",
                "ses_unknown": "general",
                "ses_missing": "general",
                "ses_run": "factory",
            },
        )

    def test_malformed_requests_return_400(self):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}/sessions",
            data=b"[]",
            method="POST",
        )
        with self.assertRaises(urllib.error.HTTPError) as caught:
            urllib.request.urlopen(req)
        self.assertEqual(caught.exception.code, 400)
        with self.assertRaises(urllib.error.HTTPError) as caught:
            urllib.request.urlopen(f"http://127.0.0.1:{self.port}/sessions?limit=abc")
        self.assertEqual(caught.exception.code, 400)

    def test_bad_content_length_returns_400(self):
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as sock:
            sock.sendall(
                b"POST /sessions HTTP/1.1\r\nHost: localhost\r\n"
                b"Content-Length: abc\r\n\r\n"
            )
            response = sock.recv(4096)
        self.assertIn(b" 400 ", response.split(b"\r\n", 1)[0])

    def test_concurrent_decision_answers_are_not_lost(self):
        card = {
            "title": "Two questions",
            "questions": [
                {"id": "q1", "label": "First", "options": [
                    {"id": "a", "label": "A"}, {"id": "b", "label": "B"}]},
                {"id": "q2", "label": "Second", "options": [
                    {"id": "a", "label": "A"}, {"id": "b", "label": "B"}]},
            ],
        }
        self._post_json("/sessions/ses_x/card", card)
        seen = []
        seen_lock = threading.Lock()

        def run(cmd, **kwargs):
            with seen_lock:
                seen.append(cmd)
            if cmd[3].endswith("/prompt"):
                import time as _time
                _time.sleep(0.1)
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "msg_u"}}), "")
            raise AssertionError(f"unexpected opencode call: {cmd}")

        results = {}

        def answer(question, option):
            results[question] = self._post_json(
                "/sessions/ses_x/decision",
                {"question": question, "option": option, "end": False},
            )[0]

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            threads = [
                threading.Thread(target=answer, args=("q1", "a")),
                threading.Thread(target=answer, args=("q2", "b")),
            ]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join()

        self.assertEqual(results, {"q1": 200, "q2": 200})
        self.assertEqual(len(seen), 2)
        code, _, raw = self._get_card("ses_x")
        self.assertEqual(code, 200)
        self.assertEqual(json.loads(raw)["answers"], {"q1": "a", "q2": "b"})

    def test_second_say_while_a_turn_runs_is_accepted(self):
        started = threading.Event()
        release = threading.Event()
        prompts = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                prompts.append(json.loads(cmd[-1])["text"])
                if len(prompts) == 1:
                    started.set()
                    release.wait(5)
                user = {"id": f"msg_u{len(prompts)}", "type": "user",
                        "time": {"created": 1000}, "text": "hello"}
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")

        first = {}

        def say_first():
            first["result"] = self._post("/sessions/ses_x/say", {"text": "one"})

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            thread = threading.Thread(target=say_first)
            thread.start()
            self.assertTrue(started.wait(5))
            code, body = self._post("/sessions/ses_x/say", {"text": "two"})
            release.set()
            thread.join()

        # The second prompt waits for the first prompt call, then goes to opencode.
        self.assertIn(code, (200, 202))
        self.assertTrue(body["accepted"])
        self.assertEqual(first["result"][0], 200)
        self.assertEqual(len(prompts), 2)
        self.assertIn("two", prompts[1])

    def test_decision_while_a_say_turn_runs_returns_409_and_keeps_card_unchanged(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        started = threading.Event()
        release = threading.Event()
        prompts = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                prompts.append(cmd)
                if len(prompts) == 1:
                    started.set()
                    release.wait(5)
                    user = {"id": "msg_u", "type": "user",
                            "time": {"created": 1000}, "text": "hello"}
                    return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "msg_d"}}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")

        say_result = {}

        def say_first():
            say_result["value"] = self._post("/sessions/ses_x/say", {"text": "one"})

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            thread = threading.Thread(target=say_first)
            thread.start()
            self.assertTrue(started.wait(5))
            code, body = self._post_json(
                "/sessions/ses_x/decision",
                {"question": "q1", "option": "a", "end": False},
            )
            release.set()
            thread.join()

        self.assertEqual(code, 409)
        self.assertFalse(body["accepted"])
        self.assertEqual(say_result["value"][0], 200)
        self.assertEqual(len(prompts), 1)
        card_code, _, raw = self._get_card("ses_x")
        self.assertEqual(card_code, 200)
        self.assertEqual(json.loads(raw).get("answers") or {}, {})

    def test_say_while_a_decision_prompt_runs_waits_for_the_lock(self):
        self._post_json("/sessions/ses_x/card", self.CARD)
        started = threading.Event()
        release = threading.Event()
        prompts = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                prompts.append(cmd)
                if len(prompts) == 1:
                    started.set()
                    release.wait(5)
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": f"msg_{len(prompts)}"}}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")

        decision_result = {}
        say_result = {}

        def decision_first():
            decision_result["value"] = self._post_json(
                "/sessions/ses_x/decision",
                {"question": "q1", "option": "a", "end": False},
            )[0]

        def say_second():
            say_result["value"] = self._post("/sessions/ses_x/say", {"text": "hello"})

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            thread = threading.Thread(target=decision_first)
            thread.start()
            self.assertTrue(started.wait(5))
            say_thread = threading.Thread(target=say_second)
            say_thread.start()
            time.sleep(0.2)
            release.set()
            say_thread.join()
            thread.join()

        code, body = say_result["value"]
        self.assertIn(code, (200, 202))
        self.assertTrue(body["accepted"])
        self.assertEqual(decision_result["value"], 200)
        self.assertEqual(len(prompts), 2)

    def test_sessions_fetches_blank_title_histories_in_parallel(self):
        sessions = {"data": [
            {"id": "ses_a", "title": "", "agent": "general",
             "time": {"updated": 200}},
            {"id": "ses_b", "title": "", "agent": "general",
             "time": {"updated": 100}},
        ]}
        title_barrier = threading.Barrier(2, timeout=5)

        def run(cmd, **kwargs):
            path = cmd[3]
            if "/message" in path and "order=asc&limit=5" in path:
                try:
                    title_barrier.wait()
                except threading.BrokenBarrierError:
                    raise AssertionError("title history calls ran sequentially")
                messages = {"data": [
                    {"type": "user", "text": "Plan the garden",
                     "time": {"created": 100}},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(messages), "")
            if "/message" in path:
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": []}), "")
            return subprocess.CompletedProcess(cmd, 0, json.dumps(sessions), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions")

        self.assertEqual(code, 200)
        self.assertEqual(
            [s["title"] for s in body["sessions"]],
            ["Plan the garden", "Plan the garden"],
        )

    def test_decision_without_card_returns_404(self):
        seen = self._decision_cli()

        code, _ = self._post_json(
            "/sessions/ses_none/decision",
            {"question": "q1", "option": "a", "end": False},
        )

        self.assertEqual(code, 404)
        self.assertEqual(seen, [])

    def test_page_post_validates_stores_and_updates(self):
        for payload in (
            {},
            {"url": "ftp://example.test:4387/session/abc"},
            {"url": "https://example.test/session/abc"},
            {"url": "https://example.test:4387/other/abc"},
            {"url": "https://example.test:4387/session/"},
            {"url": "https://example.test:4387/session/abc`"},
            {"url": "https://example.test:4387/session/abc**"},
            {"url": "https://example.test:4387/session/abc_"},
            {"url": "https://example.test:4387/session/abc", "title": 3},
        ):
            code, body = self._post_json("/sessions/ses_x/page", payload)
            self.assertEqual(code, 400, payload)
            self.assertIn("error", body)

        first = "https://example.test:4387/session/first"
        second = "https://example.test:4387/session/second"
        code, body = self._post_json(
            "/sessions/ses_x/page", {"url": first, "title": "Plan"})
        self.assertEqual(code, 200)
        self.assertEqual(body["page"], first)
        self.assertEqual([p["url"] for p in body["pages"]], [first])

        code, body = self._post_json(
            "/sessions/ses_x/page", {"url": second, "title": "Review"})
        self.assertEqual(code, 200)
        self.assertEqual([p["url"] for p in body["pages"]], [first, second])

        code, body = self._post_json(
            "/sessions/ses_x/page", {"url": first, "title": "Plan v2"})
        self.assertEqual(code, 200)
        self.assertEqual([p["url"] for p in body["pages"]], [second, first])
        updated = next(p for p in body["pages"] if p["url"] == first)
        self.assertEqual(updated["title"], "Plan v2")
        self.assertIsInstance(updated["updated"], int)
        self.assertGreaterEqual(updated["updated"], 1_000_000_000_000)
        stored = json.loads(
            (Path(self.tmp.name) / "pages" / "ses_x.json").read_text())
        self.assertEqual(stored, body["pages"])

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                {"id": "ses_x", "title": "Probe", "agent": "general",
                 "time": {"updated": 1000}},
            ]}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, listing = self._get("/sessions?limit=1")
        self.assertEqual(code, 200)
        session = listing["sessions"][0]
        self.assertEqual(session["page"], first)
        self.assertEqual(session["pages"], body["pages"])

    def test_lavish_urls_extract_from_messages_and_session_overview(self):
        url_one = "https://example.test:4387/session/one"
        url_two = "http://192.168.1.5:4387/session/two"
        raw = [
            {"type": "user", "text": f"Open {url_one}.",
             "time": {"created": 100}},
            {"type": "assistant", "time": {"created": 200},
             "content": [{"type": "text", "text": f"Done: [{url_two}]("
                          f"{url_two})"}]},
            {"type": "user", "text": "plain text", "time": {"created": 300}},
        ]
        turns = self.bridge.chat_turns(raw)
        self.assertEqual(turns[0]["page"], url_one)
        self.assertEqual(turns[1]["page"], url_two)
        self.assertNotIn("page", turns[2])
        self.assertEqual(self.bridge.extract_lavish_urls(
            f"{url_one} and {url_one}"), [url_one])
        self.assertIsNone(self.bridge.message_page("https://example.test:4387/x"))
        self.assertEqual(self.bridge.message_page(f"See `{url_one}`"), url_one)
        self.assertEqual(self.bridge.message_page(f"**{url_one}**"), url_one)
        self.assertEqual(
            self.bridge.extract_lavish_urls(f"`{url_one}` **{url_two}**"),
            [url_one, url_two],
        )

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.split("?")[0] == "/api/session":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": 1000}},
                ]}), "")
            data = list(reversed(raw)) if "order=desc" in path else raw
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": data}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, history = self._get("/sessions/ses_x/history?limit=5")
            self.assertEqual(code, 200)
            self.assertEqual(history["messages"][0]["page"], url_one)
            self.assertEqual(history["messages"][1]["page"], url_two)
            self.assertNotIn("page", history["messages"][2])
            code, listing = self._get("/sessions?limit=1&history=5")
        self.assertEqual(code, 200)
        session = listing["sessions"][0]
        self.assertEqual(session["page"], url_two)
        self.assertEqual([p["url"] for p in session["pages"]], [url_one, url_two])

    def test_pages_merge_follows_latest_occurrence_and_keeps_titles(self):
        url_a = "https://example.test:4387/session/a"
        url_b = "https://example.test:4387/session/b"
        entry, _ = self.bridge.add_page("ses_x", url_a, "Plan")
        base = entry["updated"]
        self.bridge.remember_pages("ses_x", [url_b], base + 1000)
        messages = [
            {"role": "user", "text": f"Open {url_a}", "time": base + 500},
            {"role": "user", "text": f"Open {url_b}", "time": base + 1500},
            {"role": "assistant", "text": f"Again {url_a}", "time": base + 2500},
        ]
        pages = self.bridge.session_pages("ses_x", messages)
        self.assertEqual([p["url"] for p in pages], [url_b, url_a])
        self.assertEqual(pages[-1]["updated"], base + 2500)
        self.assertEqual(pages[-1]["title"], "Plan")

        self.bridge.remember_pages("ses_y", [url_a], 100)
        self.bridge.remember_pages("ses_y", [url_b], 200)
        self.bridge.remember_pages("ses_y", [url_a], 300)
        stored = self.bridge.get_pages("ses_y")
        self.assertEqual([p["url"] for p in stored], [url_b, url_a])
        self.assertEqual(stored[-1]["updated"], 300)

        # A POST newer than an older message keeps the POST as the latest page.
        self.bridge.add_page("ses_z", url_b, "Review")
        older = self.bridge.session_pages(
            "ses_z", [{"role": "user", "text": url_a, "time": 100}])
        self.assertEqual([p["url"] for p in older], [url_a, url_b])

    def test_pages_extract_outside_preview_window(self):
        url = "https://example.test:4387/session/older"
        raw = [{"type": "user", "text": f"Open {url}", "time": {"created": 100}}]
        raw += [
            {"type": "user", "text": f"later {i}", "time": {"created": 200 + i}}
            for i in range(6)
        ]

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.split("?")[0] == "/api/session":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": 1000}},
                ]}), "")
            if "/message?" in path:
                data = list(reversed(raw)) if "order=desc" in path else raw
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": data}), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, listing = self._get("/sessions?limit=1&history=5")
        self.assertEqual(code, 200)
        session = listing["sessions"][0]
        self.assertEqual(len(session["messages"]), 5)
        self.assertEqual(session["page"], url)
        self.assertEqual([p["url"] for p in session["pages"]], [url])

    def test_cold_sessions_list_extracts_pages_and_caches_scan(self):
        url = "https://example.test:4387/session/last"
        raw = [{"type": "user", "text": f"See {url}", "time": {"created": 100}}]
        calls = []

        def run(cmd, **kwargs):
            path = cmd[3]
            calls.append(path)
            if path.split("?")[0] == "/api/session":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": 1000}},
                ]}), "")
            if "/message?" in path:
                data = list(reversed(raw)) if "order=desc" in path else raw
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": data}), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions?limit=1")
            code2, second = self._get("/sessions?limit=1")
        self.assertEqual(code, 200)
        self.assertEqual(code2, 200)
        self.assertEqual(first["sessions"][0]["page"], url)
        self.assertEqual(second["sessions"][0]["page"], url)
        self.assertEqual(sum("/message?" in path for path in calls), 1)

    def test_say_turn_response_includes_page_fields(self):
        url_user = "https://example.test:4387/session/user"
        url_answer = "https://example.test:4387/session/answer"

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                user = {
                    "id": "msg_u", "type": "user",
                    "time": {"created": 1000},
                    "payload": {"text": f"See {url_user}"},
                }
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_u", "type": "user",
                 "payload": {"text": f"See {url_user}"},
                 "time": {"created": 1000}},
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": f"Here: {url_answer}"}]},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/say", {"text": f"See {url_user}"})
        self.assertEqual(code, 200)
        self.assertEqual(body["page"], url_answer)
        self.assertEqual(body["user"]["page"], url_user)
        self.assertEqual(
            [p["url"] for p in self.bridge.get_pages("ses_x")],
            [url_user, url_answer],
        )

    def test_deleting_session_removes_page_entries(self):
        url = "https://example.test:4387/session/one"
        code, _ = self._post_json("/sessions/ses_x/page", {"url": url, "title": "Plan"})
        self.assertEqual(code, 200)
        page_file = Path(self.tmp.name) / "pages" / "ses_x.json"
        self.assertTrue(page_file.exists())

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, "{}", "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._delete("/sessions/ses_x")
        self.assertEqual(code, 200)
        self.assertTrue(body["deleted"])
        self.assertFalse(page_file.exists())

    def test_inflight_history_fetch_does_not_recreate_deleted_pages(self):
        url = "https://example.test:4387/session/late"
        started = threading.Event()
        release = threading.Event()

        def run(cmd, **kwargs):
            path = cmd[3]
            if "/message?" in path:
                started.set()
                release.wait(5)
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "u1", "type": "user", "text": f"See {url}",
                     "time": {"created": 100}},
                ]}), "")
            if path.startswith("/api/session/"):
                return subprocess.CompletedProcess(cmd, 0, "{}", "")
            raise AssertionError(f"unexpected opencode call: {path}")

        page_file = Path(self.tmp.name) / "pages" / "ses_x.json"
        result = {}

        def fetch():
            result["value"] = self._get("/sessions/ses_x/history?limit=5")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            thread = threading.Thread(target=fetch)
            thread.start()
            self.assertTrue(started.wait(5))
            code, body = self._delete("/sessions/ses_x")
            self.assertEqual(code, 200)
            self.assertTrue(body["deleted"])
            release.set()
            thread.join(5)

        self.assertEqual(result["value"][0], 200)
        self.assertFalse(page_file.exists())
        self.assertEqual(self.bridge.get_pages("ses_x"), [])

    def test_say_delete_during_prompt_does_not_recreate_pages(self):
        url = "https://example.test:4387/session/late"
        started = threading.Event()
        release = threading.Event()

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                started.set()
                release.wait(5)
                user = {
                    "id": "msg_u", "type": "user",
                    "time": {"created": 1000},
                    "payload": {"text": f"See {url}"},
                }
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            if path.endswith("/message") or "/message?" in path:
                history = {"data": [
                    {"id": "msg_u", "type": "user",
                     "payload": {"text": f"See {url}"},
                     "time": {"created": 1000}},
                    {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                     "content": [{"type": "text", "text": f"Here: {url}"}]},
                ]}
                return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")
            return subprocess.CompletedProcess(cmd, 0, "{}", "")

        page_file = Path(self.tmp.name) / "pages" / "ses_x.json"
        result = {}

        def say():
            result["value"] = self._post("/sessions/ses_x/say", {"text": f"See {url}"})

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            thread = threading.Thread(target=say)
            thread.start()
            self.assertTrue(started.wait(5))
            code, body = self._delete("/sessions/ses_x")
            self.assertEqual(code, 200)
            self.assertTrue(body["deleted"])
            release.set()
            thread.join(5)
        self.assertFalse(thread.is_alive())
        self.assertFalse(page_file.exists())
        self.assertEqual(self.bridge.get_pages("ses_x"), [])

    def test_history_hash_and_after_paths_remember_pages(self):
        url_hash = "https://example.test:4387/session/hashpage"
        url_after = "https://example.test:4387/session/afterpage"
        state = {"raw": [
            {"id": "u1", "type": "user", "text": f"See {url_hash}",
             "time": {"created": 100}},
        ]}

        def run(cmd, **kwargs):
            path = cmd[3]
            data = list(reversed(state["raw"])) if "order=desc" in path else state["raw"]
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": data}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_hash/history/hash")
            self.assertEqual(code, 200)
            self.assertEqual(
                [p["url"] for p in self.bridge.get_pages("ses_hash")], [url_hash])

            state["raw"] = state["raw"] + [
                {"id": "u2", "type": "user", "text": f"Now {url_after}",
                 "time": {"created": 200}},
            ]
            code, tail = self._get(
                f"/sessions/ses_after/history?limit=5&after={first['hash']}")
            self.assertEqual(code, 200)
            self.assertTrue(tail["changed"])
            self.assertFalse(tail["reset"])
            self.assertEqual(tail["messages"][-1]["page"], url_after)
            after_urls = [p["url"] for p in self.bridge.get_pages("ses_after")]
            self.assertEqual(after_urls[-1], url_after)
            self.assertIn(url_hash, after_urls)

            code, reset = self._get(
                "/sessions/ses_reset/history?limit=5&after=unknown-hash")
            self.assertEqual(code, 200)
            self.assertTrue(reset["reset"])
            self.assertEqual(
                [p["url"] for p in self.bridge.get_pages("ses_reset")],
                [url_hash, url_after],
            )

    def test_history_before_path_remembers_pages(self):
        url = "https://example.test:4387/session/olderpage"
        raw = [
            {"id": f"u{i}", "type": "user",
             "text": f"See {url}" if i == 0 else f"q{i}",
             "time": {"created": 1000 + i * 10}}
            for i in range(25)
        ]

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.split("?")[0] == "/api/session":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": 5000}},
                ]}), "")
            query = parse_qs(urlparse(path).query)
            limit = int(query["limit"][0])
            cursor = query.get("cursor", [None])[0]
            offset = int(cursor[1:]) if cursor else 0
            remaining = raw[:len(raw) - offset] if offset else raw
            page = list(reversed(remaining[-limit:]))
            next_offset = offset + len(page)
            next_cursor = f"c{next_offset}" if next_offset < len(raw) else None
            body = {"data": page, "cursor": {"next": next_cursor}}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(body), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions/ses_x/history?limit=2&before=")
            self.assertEqual(code, 200)
            self.assertNotIn("page", first["messages"][0])
            self.assertEqual(self.bridge.get_pages("ses_x"), [])

            code, second = self._get(
                f"/sessions/ses_x/history?limit=2&before={first['next']}")
            self.assertEqual(code, 200)
            self.assertEqual(second["messages"][0]["page"], url)
            self.assertEqual(
                [p["url"] for p in self.bridge.get_pages("ses_x")], [url])

            code, listing = self._get("/sessions?limit=1")
            self.assertEqual(code, 200)
            session = listing["sessions"][0]
            self.assertEqual(session["page"], url)
            self.assertEqual([p["url"] for p in session["pages"]], [url])

    def test_cold_list_then_history_reuses_first_fetch(self):
        url = "https://example.test:4387/session/window"
        calls = []

        def run(cmd, **kwargs):
            path = cmd[3]
            calls.append(path)
            if path.split("?")[0] == "/api/session":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": [
                    {"id": "ses_x", "title": "Probe", "agent": "general",
                     "time": {"updated": 1000}},
                ]}), "")
            if "/message?" in path:
                raw = [
                    {"type": "user", "text": f"msg {i}", "time": {"created": 100 + i}}
                    for i in range(6)
                ]
                raw[-1]["text"] = f"See {url}"
                data = list(reversed(raw)) if "order=desc" in path else raw
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": data}), "")
            raise AssertionError(f"unexpected opencode call: {path}")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, first = self._get("/sessions?limit=1")
            code2, second = self._get("/sessions?limit=1&history=5")
        self.assertEqual(code, 200)
        self.assertEqual(code2, 200)
        self.assertEqual(first["sessions"][0]["page"], url)
        session = second["sessions"][0]
        self.assertEqual(session["page"], url)
        self.assertEqual([m["text"] for m in session["messages"]], [
            "msg 1", "msg 2", "msg 3", "msg 4", f"See {url}",
        ])
        self.assertEqual(session["messages"][-1]["page"], url)
        self.assertEqual(sum("/message?" in path for path in calls), 1)

    def test_deleting_session_with_pending_turn_keeps_pages_gone(self):
        sid = "ses_x"
        url = "https://example.test:4387/session/deleted"
        generation = self.bridge._page_generation(sid)

        self.bridge._delete_pages(sid)
        self.bridge.remember_pages(sid, [url], 2000, generation)

        self.assertEqual(self.bridge.get_pages(sid), [])
        self.assertFalse((Path(self.tmp.name) / "pages" / "ses_x.json").exists())

    def test_audio_route_transcribes_pcm_and_starts_turn(self):
        pcm = b"\x01\x00" * 16000
        seen, prompts = [], []
        turn_run = self._turn_run()

        def run(cmd, **kwargs):
            if cmd[3].endswith("/prompt"):
                prompts.append(json.loads(cmd[-1])["text"])
            return turn_run(cmd, **kwargs)

        def transcribe(data, session):
            seen.append((data, session))
            return 200, "Hallo Welt"

        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm", side_effect=transcribe), \
                unittest.mock.patch.object(
                    self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post_raw("/sessions/ses_x/audio", pcm, "audio/l16")

        self.assertEqual(code, 200)
        self.assertEqual(body["answer"], "Hi")
        self.assertEqual(body["user"]["text"], "Hallo Welt")
        self.assertEqual(seen, [(pcm, "ses_x")])
        self.assertEqual(len(prompts), 1)
        self.assertIn("Hallo Welt", prompts[0])
        self.assertNotIn(base64.b64encode(pcm).decode(), prompts[0])
        self.assertNotIn(pcm.decode("latin-1"), prompts[0])

    def test_audio_route_accepts_multipart_wav(self):
        pcm = b"\x02\x00" * 800
        wav = self.bridge.pcm_to_wav(pcm)
        boundary = "ae-boundary"
        body = (
            f"--{boundary}\r\n"
            'Content-Disposition: form-data; name="file"; filename="voice.wav"\r\n'
            "Content-Type: audio/wav\r\n\r\n"
        ).encode() + wav + f"\r\n--{boundary}--\r\n".encode()
        seen = []

        def transcribe(data, session):
            seen.append(data)
            return 200, "Hallo Welt"

        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm", side_effect=transcribe), \
                unittest.mock.patch.object(
                    self.bridge.subprocess, "run", side_effect=self._turn_run()):
            code, _ = self._post_raw(
                "/sessions/ses_x/audio", body,
                f"multipart/form-data; boundary={boundary}")

        self.assertEqual(code, 200)
        self.assertEqual(seen, [pcm])

    def test_audio_route_rejects_multipart_mp3(self):
        # An MP3 part must be refused, not wrapped as PCM: the model would
        # transcribe noise and start a turn with hallucinated text.
        boundary = "ae-boundary"
        body = (
            f"--{boundary}\r\n"
            'Content-Disposition: form-data; name="file"; filename="voice.mp3"\r\n'
            "Content-Type: audio/mpeg\r\n\r\n"
        ).encode() + b"ID3-not-pcm" + f"\r\n--{boundary}--\r\n".encode()
        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm") as transcribe:
            code, reply = self._post_raw(
                "/sessions/ses_x/audio", body,
                f"multipart/form-data; boundary={boundary}")

        self.assertEqual(code, 400)
        self.assertIn("unsupported audio type", reply["error"])
        transcribe.assert_not_called()

    def test_audio_route_rejects_oversize_body(self):
        # 16 MB is past the socket buffers on both sides, so the client cannot
        # finish writing before it reads the answer: a 413 proves the handler
        # drained the body instead of closing the connection under it.
        with unittest.mock.patch.object(self.bridge, "AUDIO_MAX_BYTES", 64 * 1024):
            code, body = self._post_raw(
                "/sessions/ses_x/audio", b"\x00" * (16 * 1024 * 1024), "audio/l16")
        self.assertEqual(code, 413)
        self.assertIn("larger than", body["error"])

    def test_audio_route_rejects_unsupported_type(self):
        code, body = self._post_raw(
            "/sessions/ses_x/audio", b"\x00\x00", "audio/mpeg")
        self.assertEqual(code, 400)
        self.assertIn("unsupported audio type", body["error"])

    def test_audio_route_rejects_busy_session(self):
        lock = self.bridge._session_lock("ses_x", "turn")
        lock.acquire()
        try:
            code, body = self._post_raw(
                "/sessions/ses_x/audio", b"\x00\x00", "audio/l16")
        finally:
            lock.release()
        self.assertEqual(code, 409)
        self.assertFalse(body["accepted"])

    def test_audio_transcription_does_not_block_a_typed_say(self):
        transcribing = threading.Event()
        release = threading.Event()
        prompts = []

        def transcribe(data, session):
            transcribing.set()
            self.assertTrue(release.wait(10))
            return 200, "Hallo"

        def run(cmd, **kwargs):
            path = cmd[3]
            if path.endswith("/prompt"):
                text = json.loads(cmd[-1])["text"]
                prompts.append(text)
                user = {
                    "id": f"msg_{len(prompts)}", "type": "user",
                    "time": {"created": 1000 * len(prompts)},
                    "payload": {"text": text},
                }
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": user}), "")
            if path.endswith("/wait"):
                return subprocess.CompletedProcess(cmd, 0, "", "")
            history = {"data": [
                {"id": "msg_a", "type": "assistant", "time": {"created": 2000},
                 "content": [{"type": "text", "text": "Hi"}]},
                {"id": "msg_idle", "type": "idle", "outcome": "succeeded",
                 "time": {"created": 2001}},
            ]}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(history), "")

        uploaded = {}

        def upload():
            uploaded["reply"] = self._post_raw(
                "/sessions/ses_x/audio", b"\x00\x00", "audio/l16")

        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm", side_effect=transcribe), \
                unittest.mock.patch.object(
                    self.bridge.subprocess, "run", side_effect=run):
            thread = threading.Thread(target=upload)
            thread.start()
            self.assertTrue(transcribing.wait(5))
            code, _ = self._post("/sessions/ses_x/say", {"text": "typed"})
            self.assertEqual(code, 200)
            self.assertTrue(any("typed" in prompt for prompt in prompts))
            release.set()
            thread.join(10)
            self.assertFalse(thread.is_alive())

        self.assertIn(uploaded["reply"][0], (200, 202))
        self.assertTrue(any("Hallo" in prompt for prompt in prompts))

    def test_audio_while_turn_runs_steers_into_the_same_turn(self):
        self.bridge.set_turn("ses_x", {
            "id": "turn_1",
            "state": "pending",
            "created": 1,
            "user": {"text": "first", "time": 1000},
            "user_id": "msg_u",
        })
        prompts = []

        def run(cmd, **kwargs):
            path = cmd[3]
            if not path.endswith("/prompt"):
                raise AssertionError(path)
            prompts.append(json.loads(cmd[-1])["text"])
            return subprocess.CompletedProcess(
                cmd, 0,
                json.dumps({"data": {"id": "msg_u2", "type": "user",
                                     "time": {"created": 2000}, "text": "Hallo"}}),
                "",
            )

        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm", return_value=(200, "Hallo")), \
                unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post_raw(
                "/sessions/ses_x/audio", b"\x00\x00", "audio/l16")

        self.assertEqual(code, 202)
        self.assertTrue(body["pending"])
        self.assertEqual(body["turn"], "turn_1")
        self.assertEqual(body["user"]["text"], "Hallo")
        self.assertEqual(body["user_id"], "msg_u2")
        self.assertEqual(len(prompts), 1)
        self.assertIn("Hallo", prompts[0])
        self.assertEqual(self.bridge.get_turn("ses_x")["user"]["text"], "first")

    def test_audio_route_reports_transcription_error(self):
        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm",
                return_value=(502, "OpenCode Go HTTP 500: model overloaded")):
            code, body = self._post_raw(
                "/sessions/ses_x/audio", b"\x00\x00", "audio/l16")

        self.assertEqual(code, 502)
        self.assertIn("transcription failed", body["error"])
        self.assertIn("model overloaded", body["error"])

    def test_audio_route_reports_timeout(self):
        with unittest.mock.patch.object(
                self.bridge, "transcribe_pcm",
                return_value=(504, "OpenCode Go timed out after 120 s")):
            code, body = self._post_raw(
                "/sessions/ses_x/audio", b"\x00\x00", "audio/l16")

        self.assertEqual(code, 504)
        self.assertIn("timed out", body["error"])

    def test_audio_route_reports_missing_key(self):
        env = {k: v for k, v in os.environ.items() if k != "OPENCODE_GO_API_KEY"}
        with unittest.mock.patch.dict(os.environ, env, clear=True), \
                unittest.mock.patch.object(
                    self.bridge, "GO_AUTH_DB",
                    Path(self.tmp.name) / "missing.db"), \
                unittest.mock.patch.object(self.bridge, "_GO_KEY", None):
            code, body = self._post_raw(
                "/sessions/ses_x/audio", b"\x00\x00", "audio/l16")

        self.assertEqual(code, 503)
        self.assertIn("key missing", body["error"])


class ModelApiTest(unittest.TestCase):
    MODELS = [
        {
            "id": "glm-5.3-fast",
            "modelID": "glm-5.3-fast",
            "providerID": "opencode-go",
            "type": "chat",
            "name": "GLM-5.3 Fast",
            "capabilities": {
                "tools": True,
                "input": ["text", "image"],
                "output": ["text"],
                "temperature": True,
            },
            "variants": [
                {"id": "low", "settings": {"reasoningEffort": "low"}},
                {"id": "high", "settings": {"reasoningEffort": "high"}},
            ],
            "enabled": True,
        },
        {
            "id": "deepseek-v4.1-flash",
            "modelID": "deepseek-v4.1-flash",
            "providerID": "opencode-go",
            "type": "chat",
            "name": "DeepSeek V4.1 Flash",
            "capabilities": {
                "tools": False,
                "input": ["text"],
                "output": ["text"],
                "temperature": False,
            },
            "variants": [],
            "enabled": False,
        },
        {
            "id": "image-model",
            "providerID": "openrouter",
            "type": "image",
            "name": "Image Model",
            "variants": [],
            "enabled": True,
        },
    ]

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

        class QuietHandler(self.bridge.Handler):
            def log_message(self, fmt, *args):
                pass

        self.server = self.bridge.ThreadingHTTPServer(
            ("127.0.0.1", 0), QuietHandler, bridge=self.bridge)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def _get(self, path: str):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}{path}") as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _post(self, path: str, payload: dict):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}",
            data=json.dumps(payload).encode(),
            method="POST",
        )
        try:
            with urllib.request.urlopen(req) as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def _model_run(self, sent=None, switched=None):
        def run(cmd, **kwargs):
            path = cmd[3]
            if cmd[2] == "POST" and path.endswith("/model"):
                if sent is not None:
                    sent.append(json.loads(cmd[-1]))
                if isinstance(switched, subprocess.CompletedProcess):
                    return switched
                return subprocess.CompletedProcess(cmd, 0, "", "")
            if path.startswith("/api/model/default"):
                return subprocess.CompletedProcess(cmd, 0, json.dumps({
                    "data": {
                        "id": "subq-savant-1.4-free",
                        "providerID": "opencode-go",
                        "type": "chat",
                        "name": "SubQ Savant 1.4 Free",
                        "experimental": {"defaultVariant": "high"},
                    },
                }), "")
            if path.startswith("/api/model"):
                return subprocess.CompletedProcess(cmd, 0, json.dumps({
                    "location": {"directory": "/home/pi/code"},
                    "data": self.MODELS,
                }), "")
            raise AssertionError(f"unexpected call: {cmd}")
        return run

    def test_models_parses_chat_models_and_caches(self):
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return self._model_run()(cmd, **kwargs)

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/models")
            self.assertEqual(code, 200)
            self.assertEqual([m["id"] for m in body["models"]], [
                "glm-5.3-fast", "deepseek-v4.1-flash"])
            first = body["models"][0]
            self.assertEqual(first["id"], "glm-5.3-fast")
            self.assertEqual(first["providerID"], "opencode-go")
            self.assertEqual(first["name"], "GLM-5.3 Fast")
            self.assertEqual(first["variants"], ["low", "high"])
            self.assertTrue(first["enabled"])
            self.assertEqual(first["capabilities"], {
                "tools": True,
                "input": ["text", "image"],
                "output": ["text"],
                "temperature": True,
            })
            self.assertFalse(body["models"][1]["enabled"])
            self.assertEqual(body["models"][1]["variants"], [])

            query = parse_qs(urlparse(seen[0][3]).query)
            self.assertTrue(seen[0][3].startswith("/api/model?"))
            self.assertEqual(query["location[directory]"], ["/home/pi/code"])
            self.assertEqual(query["types"], ["chat"])

            code, again = self._get("/models")
            self.assertEqual(code, 200)
            self.assertEqual(again, body)
            self.assertEqual(len(seen), 1)

    def test_models_cache_expires_after_ttl(self):
        calls = []

        def run(cmd, **kwargs):
            calls.append(cmd)
            return self._model_run()(cmd, **kwargs)

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            with unittest.mock.patch.object(
                self.bridge.time, "monotonic", side_effect=[100.0, 120.0]
            ):
                status, first = self.bridge.list_models()
                status2, second = self.bridge.list_models()
            self.assertEqual((status, status2), (200, 200))
            self.assertEqual(len(calls), 1)
            self.assertEqual(first, second)
            with unittest.mock.patch.object(
                self.bridge.time,
                "monotonic",
                return_value=100.0 + self.bridge.MODEL_CACHE_TTL + 1,
            ):
                status, _ = self.bridge.list_models()
            self.assertEqual(status, 200)
            self.assertEqual(len(calls), 2)

    def test_models_errors_are_clear_and_not_cached(self):
        def missing(cmd, **kwargs):
            raise FileNotFoundError("opencode")

        with unittest.mock.patch.object(
            self.bridge.subprocess, "run", side_effect=missing
        ):
            code, body = self._get("/models")
        self.assertEqual(code, 503)
        self.assertIn("opencode", body["error"].lower())

        def unavailable(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 1, json.dumps({"message": "provider catalog down"}),
                "HTTP 502 Bad Gateway\n")

        with unittest.mock.patch.object(
            self.bridge.subprocess, "run", side_effect=unavailable
        ):
            code, body = self._get("/models")
        self.assertEqual(code, 502)
        self.assertEqual(body["error"], "provider catalog down")

        with unittest.mock.patch.object(
            self.bridge.subprocess, "run", side_effect=self._model_run()
        ):
            code, body = self._get("/models")
        self.assertEqual(code, 200)
        self.assertEqual(len(body["models"]), 2)

    def test_parse_model_skips_malformed_entries(self):
        self.assertIsNone(self.bridge.parse_model(None))
        self.assertIsNone(self.bridge.parse_model({"id": "x"}))
        self.assertIsNone(self.bridge.parse_model({"providerID": "p"}))
        self.assertIsNone(self.bridge.parse_model_ref({"id": "x"}))
        parsed = self.bridge.parse_model({
            "id": "m", "providerID": "p", "variants": ["a", {"id": "b"}, {"id": "b"}, 3],
        })
        self.assertEqual(parsed["name"], "m")
        self.assertEqual(parsed["variants"], ["a", "b"])
        self.assertTrue(parsed["enabled"])
        self.assertNotIn("capabilities", parsed)
        self.assertEqual(
            self.bridge.parse_model_ref({"id": " m ", "providerID": " p ", "variant": " "}),
            {"id": "m", "providerID": "p", "variant": None},
        )

    def test_session_model_returns_current_model(self):
        def run(cmd, **kwargs):
            self.assertEqual(cmd[2], "GET")
            self.assertEqual(cmd[3], "/api/session/ses_x")
            return subprocess.CompletedProcess(cmd, 0, json.dumps({
                "data": {
                    "id": "ses_x",
                    "model": {
                        "id": "glm-5.3-fast",
                        "providerID": "opencode-go",
                        "variant": "high",
                    },
                },
            }), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/model")
        self.assertEqual(code, 200)
        self.assertEqual(body, {
            "id": "glm-5.3-fast",
            "providerID": "opencode-go",
            "variant": "high",
        })

    def test_session_model_falls_back_to_default_model(self):
        def run(cmd, **kwargs):
            path = cmd[3]
            if path == "/api/session/ses_x":
                return subprocess.CompletedProcess(cmd, 0, json.dumps({
                    "data": {
                        "id": "ses_x",
                        "model": None,
                        "location": {"directory": "/home/pi/code"},
                    },
                }), "")
            self.assertTrue(path.startswith("/api/model/default?"))
            query = parse_qs(urlparse(path).query)
            self.assertEqual(query["location[directory]"], ["/home/pi/code"])
            return self._model_run()(cmd, **kwargs)

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/model")
        self.assertEqual(code, 200)
        self.assertEqual(body, {
            "id": "subq-savant-1.4-free",
            "providerID": "opencode-go",
            "variant": "high",
        })

    def test_session_model_maps_missing_session_error(self):
        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(
                cmd, 1,
                json.dumps({"_tag": "SessionNotFoundError",
                            "message": "Session not found: ses_x"}),
                "HTTP 404 Not Found\n")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._get("/sessions/ses_x/model")
        self.assertEqual(code, 404)
        self.assertEqual(body["error"], "Session not found: ses_x")

    def test_session_model_switch_posts_model_ref_and_returns_it(self):
        sent = []
        with unittest.mock.patch.object(
            self.bridge.subprocess, "run", side_effect=self._model_run(sent=sent)
        ):
            code, body = self._post("/sessions/ses_x/model", {
                "model": {
                    "id": "glm-5.3-fast",
                    "providerID": "opencode-go",
                    "variant": "high",
                },
            })
            self.assertEqual(code, 200)
            self.assertEqual(body, {
                "id": "glm-5.3-fast",
                "providerID": "opencode-go",
                "variant": "high",
            })
            self.assertEqual(sent, [{
                "model": {
                    "id": "glm-5.3-fast",
                    "providerID": "opencode-go",
                    "variant": "high",
                },
            }])

            code, body = self._post("/sessions/ses_x/model", {
                "model": {"id": "glm-5.3-fast", "providerID": "opencode-go"},
            })
        self.assertEqual(code, 200)
        self.assertEqual(body["variant"], "default")
        self.assertNotIn("variant", sent[-1]["model"])

    def test_session_model_switch_validates_body_and_model_choice(self):
        sent = []
        invalid_payloads = [
            {},
            {"model": "glm-5.3-fast"},
            {"model": {"providerID": "opencode-go"}},
            {"model": {"id": "glm-5.3-fast"}},
            {"model": {"id": "glm-5.3-fast", "providerID": "opencode-go", "variant": 3}},
            {"model": {"id": "nope", "providerID": "opencode-go"}},
            {"model": {"id": "glm-5.3-fast", "providerID": "nope"}},
            {"model": {"id": "glm-5.3-fast", "providerID": "opencode-go",
                       "variant": "bogus"}},
            {"model": {"id": "deepseek-v4.1-flash", "providerID": "opencode-go",
                       "variant": "high"}},
        ]
        with unittest.mock.patch.object(
            self.bridge.subprocess, "run", side_effect=self._model_run(sent=sent)
        ):
            for payload in invalid_payloads:
                code, body = self._post("/sessions/ses_x/model", payload)
                self.assertEqual(code, 400, payload)
                self.assertIn("error", body)
        self.assertEqual(sent, [])

    def test_session_model_switch_maps_opencode_errors(self):
        switched = subprocess.CompletedProcess(
            ["opencode"], 1,
            json.dumps({"_tag": "SessionNotFoundError",
                        "message": "Session not found: ses_x"}),
            "HTTP 404 Not Found\n")
        with unittest.mock.patch.object(
            self.bridge.subprocess,
            "run",
            side_effect=self._model_run(switched=switched),
        ):
            code, body = self._post("/sessions/ses_x/model", {
                "model": {"id": "glm-5.3-fast", "providerID": "opencode-go"},
            })
        self.assertEqual(code, 404)
        self.assertEqual(body["error"], "Session not found: ses_x")

    def test_session_model_switch_reports_model_list_outage(self):
        sent = []

        def run(cmd, **kwargs):
            if cmd[2] == "POST":
                sent.append(cmd)
                return subprocess.CompletedProcess(cmd, 0, "", "")
            raise FileNotFoundError("opencode")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            code, body = self._post("/sessions/ses_x/model", {
                "model": {"id": "glm-5.3-fast", "providerID": "opencode-go"},
            })
        self.assertEqual(code, 503)
        self.assertIn("opencode", body["error"].lower())
        self.assertEqual(sent, [])


class SessionKindRuleTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def test_kind_rule_and_fallback(self):
        kind = self.bridge.session_kind
        self.assertEqual(kind("ses_card", {"agent": "general"}), "general")
        self.assertEqual(kind("ses_work", {"agent": "work"}), "work")
        self.assertEqual(kind("ses_factory", {"agent": "factory"}), "factory")
        self.assertEqual(kind("ses_unknown", {"agent": "explore"}), "general")
        self.assertEqual(kind("ses_missing", {}), "general")
        self.assertEqual(kind("ses_null", {"agent": None}), "general")
        self.bridge.set_card("ses_card", {"title": "Card", "questions": []})
        self.assertEqual(kind("ses_card", {"agent": "general"}), "decision")

    def test_factory_runner_session_without_agent_uses_workspace(self):
        kind = self.bridge.session_kind
        payload = {
            "id": "ses_d6cabb253ffeb99ptVmqGgD8z8",
            "title": "Issue #78 round 3 review",
            "projectID": "4cc5b5bec3c617204ce07d8c17795ffcdd98bd17",
            "location": {"directory":
                "/mnt/oc-storage/factory/agent-everywhere/"
                "78-phone-make-session-loading-dramatically"},
            "time": {"created": 1797768106936, "updated": 1797768282972},
        }
        self.assertEqual(kind("ses_d6cabb253ffeb99ptVmqGgD8z8", payload), "factory")
        self.assertEqual(
            kind("ses_null_factory", {**payload, "agent": None}), "factory")

    def test_plain_session_outside_factory_stays_general(self):
        kind = self.bridge.session_kind
        self.assertEqual(kind("ses_plain", {
            "agent": None,
            "location": {"directory": "/home/pi/code/immobilienagent"},
        }), "general")
        self.bridge.set_card("ses_factory_card", {"title": "Card", "questions": []})
        self.assertEqual(kind("ses_factory_card", {
            "location": {"directory": "/mnt/oc-storage/factory/agent-everywhere/76"},
        }), "decision")


class DesignSystemTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tokens = json.loads(
            (ROOT / "design/agent-everywhere/tokens.json").read_text())
        cls.kt_path = (
            ROOT / "shared/src/commonMain/kotlin/de/hohlbein/agenteverywhere/"
            "shared/DesignTokens.kt")
        cls.kt = cls.kt_path.read_text()

    @staticmethod
    def camel(name):
        parts = name.split("-")
        return parts[0] + "".join(part[:1].upper() + part[1:] for part in parts[1:])

    @staticmethod
    def block(text, name):
        match = re.search(r"object " + name + r" \{(.*?)\n    \}\n", text, re.S)
        assert match, f"missing {name} block"
        return match.group(1)

    def theme_colors(self, block, theme):
        match = re.search(
            r"val " + theme + r" = ThemeColors\((.*?)\n        \)", block, re.S)
        self.assertIsNotNone(match)
        return {
            key: value.upper()
            for key, value in re.findall(
                r"(\w+) = 0x([0-9A-Fa-f]{8})L", match.group(1))
        }

    def test_colors_match_tokens_json(self):
        block = self.block(self.kt, "Colors")
        color_tokens = self.tokens["color"]["tokens"]
        raw = {t["name"]: t["value"] for t in color_tokens}
        for theme in ("Light", "Dark"):
            actual = self.theme_colors(block, theme)
            key = theme.lower()
            expected = {}
            for name, value in raw.items():
                if isinstance(value, str):
                    hex_value = raw[value.strip("{}")][key]
                else:
                    hex_value = value[key]
                expected[self.camel(name)] = "FF" + hex_value.lstrip("#").upper()
            self.assertEqual(actual, expected)

    def test_type_styles_match_tokens_json(self):
        block = self.block(self.kt, "Type")
        style_pattern = re.compile(
            r"val (\w+) = TypeStyle\((\w+), ([\d.-]+)f, ([\d.-]+)f, "
            r"(\d+), ([\d.-]+)f\)")
        actual = {}
        for name, family, size, line, weight, spacing in style_pattern.findall(block):
            actual[name.lower()] = {
                "family": family.replace("Family", "").lower(),
                "fontSize": float(size),
                "lineHeight": float(line),
                "fontWeight": int(weight),
                "letterSpacing": float(spacing),
            }
        expected = {}
        for group in self.tokens["type"]["groups"]:
            for style in group["styles"]:
                letter_spacing = style.get("letterSpacing", "0em")
                expected[style["name"]] = {
                    "family": style.get("family", group["family"]),
                    "fontSize": float(style["fontSize"].removesuffix("px")),
                    "lineHeight": float(style["lineHeight"].removesuffix("px")),
                    "fontWeight": style["fontWeight"],
                    "letterSpacing": float(letter_spacing.removesuffix("em")),
                }
        self.assertEqual(actual, expected)

    def test_spacing_radius_and_shadow_match_tokens_json(self):
        spacing = {
            "space-" + number: float(value)
            for number, value in re.findall(
                r"const val Space(\d+) = ([\d.]+)f",
                self.block(self.kt, "Spacing"),
            )
        }
        self.assertEqual(
            spacing,
            {
                token["name"]: float(token["value"].removesuffix("px"))
                for token in self.tokens["spacing"]["tokens"]
            },
        )
        radius = {
            {"Small": "radius-sm", "Medium": "radius-md",
             "Large": "radius-lg", "Full": "radius-full"}[name]: float(value)
            for name, value in re.findall(
                r"const val (\w+) = ([\d.]+)f", self.block(self.kt, "Radius"))
        }
        self.assertEqual(
            radius,
            {
                token["name"]: float(token["value"].removesuffix("px"))
                for token in self.tokens["radius"]["tokens"]
            },
        )
        shadow_lines = re.findall(
            r"val (\w+) = Shadow\(([-\d.]+)f, ([-\d.]+)f, ([-\d.]+)f, "
            r"0x([0-9A-Fa-f]+)L, ([-\d.]+)f\)",
            self.block(self.kt, "Shadows"),
        )
        actual_shadows = {}
        for name, x, y, blur, rgb, alpha in shadow_lines:
            state = "Light" if name.endswith("Light") else "Dark"
            token_name = "shadow-" + name.removesuffix(state).lower()
            actual_shadows[(token_name, state.lower())] = (
                float(x), float(y), float(blur), rgb.upper(), float(alpha))
        expected_shadows = {}
        css = re.compile(
            r"^(-?\d+)(?:px)? (-?\d+)px (\d+)px rgba\((\d+),(\d+),(\d+),([\d.]+)\)$")
        for token in self.tokens["shadow"]["tokens"]:
            for state in ("light", "dark"):
                match = css.match(token["value"][state])
                self.assertIsNotNone(match, token["value"][state])
                x, y, blur, r, g, b, alpha = match.groups()
                rgb = "".join(f"{int(part):02X}" for part in (r, g, b))
                expected_shadows[(token["name"], state)] = (
                    float(x), float(y), float(blur), rgb, float(alpha))
        self.assertEqual(actual_shadows, expected_shadows)

    def test_session_icons_cover_all_kinds(self):
        mapping = dict(re.findall(
            r"SessionKind\.(\w+) -> R\.drawable\.(session_\w+)",
            (ROOT / "shared/src/androidMain/kotlin/de/hohlbein/agenteverywhere/"
             "shared/SessionIcons.kt").read_text(),
        ))
        self.assertEqual(
            set(mapping),
            {"GENERAL", "DECISION", "WORK", "FACTORY"},
        )
        self.assertEqual(len(set(mapping.values())), 4)
        for drawable in mapping.values():
            self.assertTrue(
                (ROOT / "shared/src/androidMain/res/drawable" /
                 f"{drawable}.xml").exists(),
                drawable,
            )

    def test_status_icons_live_in_shared_and_cover_all_states(self):
        source = (
            ROOT / "shared/src/androidMain/kotlin/de/hohlbein/agenteverywhere/"
            "shared/StatusIcons.kt"
        ).read_text()
        names = set(re.findall(r"R\.drawable\.(ic_status_\w+)", source))
        self.assertEqual(
            names,
            {
                "ic_status_bridge",
                "ic_status_bridge_checking",
                "ic_status_bridge_offline",
                "ic_status_vpn",
                "ic_status_vpn_offline",
            },
        )
        for drawable in names:
            self.assertTrue(
                (ROOT / "shared/src/androidMain/res/drawable" / f"{drawable}.xml").exists(),
                drawable,
            )
            self.assertFalse(
                (ROOT / "car/src/main/res/drawable" / f"{drawable}.xml").exists(),
                drawable,
            )
        self.assertTrue(
            (ROOT / "shared/src/androidMain/kotlin/de/hohlbein/agenteverywhere/"
             "shared/VpnWatcher.kt").exists()
        )
        self.assertFalse(
            (ROOT / "car/src/main/kotlin/de/hohlbein/agenteverywhere/car/"
             "VpnWatcher.kt").exists()
        )

    def test_launcher_icon_and_logos_are_wired(self):
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
        self.assertIn('android:icon="@mipmap/ic_launcher"', manifest)
        adaptive = (
            ROOT / "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml"
        ).read_text()
        for layer in ("background", "foreground", "monochrome"):
            self.assertIn(f'@drawable/ic_launcher_{layer}', adaptive)
            self.assertTrue(
                (ROOT / f"app/src/main/res/drawable/ic_launcher_{layer}.xml").exists())
        for logo in ("ae_mark", "ae_mark_dark", "ae_wordmark", "ae_lockup"):
            self.assertTrue(
                (ROOT / f"app/src/main/res/drawable/{logo}.xml").exists(), logo)


class SessionLoadTimingTest(unittest.TestCase):
    @staticmethod
    def _harness():
        spec = importlib.util.spec_from_file_location(
            "session_load_timing", ROOT / "tools" / "session_load_timing.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def test_aggregate_load_beats_legacy_serial_path(self):
        result = self._harness().benchmark(sessions=10, latency=0.03, messages=5)

        self.assertLess(result["cold"] * 2, result["legacy"])
        self.assertLess(result["warm"], result["cold"])
        self.assertEqual(result["two_phase_list_calls"], 1)
        self.assertEqual(result["active_calls"], 0)

    def test_blank_title_load_stays_bounded(self):
        result = self._harness().benchmark(
            sessions=10, latency=0.03, messages=5, blank_titles=True)

        self.assertLess(result["cold"] * 2, result["legacy"])
        self.assertLess(result["warm"], result["cold"])
        self.assertEqual(result["two_phase_list_calls"], 1)
        self.assertEqual(result["active_calls"], 0)


def _parse_systemd_unit(text):
    sections = {}
    current = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith(("#", ";")):
            continue
        if line.startswith("[") and line.endswith("]"):
            current = line[1:-1]
            sections.setdefault(current, {})
            continue
        if current is None or "=" not in line:
            continue
        key, value = line.split("=", 1)
        sections[current].setdefault(key.strip(), []).append(value.strip())
    return sections


class DeploymentConfigTest(unittest.TestCase):
    def _service(self):
        unit = (ROOT / "deploy/agent-everywhere.service").read_text()
        return _parse_systemd_unit(unit).get("Service", {})

    def test_bridge_unit_sets_explicit_session_directory(self):
        service = self._service()
        self.assertEqual(
            service.get("WorkingDirectory"),
            ["/home/pi/code/agent-everywhere"],
        )
        environment = {}
        for entry in service.get("Environment", []):
            for assignment in shlex.split(entry):
                name, value = assignment.split("=", 1)
                environment[name] = value
        self.assertEqual(
            environment.get("AGENT_EVERYWHERE_SESSION_DIRECTORY"),
            "/home/pi/code",
        )

    def test_bridge_unit_reads_the_optional_go_key_file(self):
        self.assertEqual(
            self._service().get("EnvironmentFile"),
            ["-/etc/agent-everywhere.env"],
        )

    def test_bridge_session_directory_works_from_unit_environment(self):
        environment = {}
        for entry in self._service().get("Environment", []):
            for assignment in shlex.split(entry):
                name, value = assignment.split("=", 1)
                environment[name] = value
        with tempfile.TemporaryDirectory() as tmp:
            with unittest.mock.patch.dict(os.environ, environment):
                bridge = _load_bridge(Path(tmp))
            seen = []

            def run(cmd, **kwargs):
                seen.append(cmd)
                return subprocess.CompletedProcess(
                    cmd, 0, json.dumps({"data": {"id": "ses_deploy"}}), "")

            with unittest.mock.patch.object(bridge.subprocess, "run", side_effect=run):
                status, _ = bridge.create_session("probe")

        self.assertEqual(status, 200)
        self.assertEqual(
            json.loads(seen[-1][-1])["location"],
            {"directory": environment["AGENT_EVERYWHERE_SESSION_DIRECTORY"]},
        )


class BridgeUseCaseTest(unittest.TestCase):
    """The Bridge use cases run synchronously, without a server or threads."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def test_instances_do_not_share_state(self):
        other = _load_bridge(Path(self.tmp.name) / "other")
        self.bridge.set_channel("ses_x", {"channel": "car"})
        self.bridge.set_card("ses_x", {"title": "T", "questions": []})

        self.assertEqual(other.get_channel("ses_x"), {})
        self.assertIsNone(other.get_card("ses_x"))
        self.assertIsNot(self.bridge._HISTORY_CACHE, other._HISTORY_CACHE)

    def test_pages_use_case_stores_and_validates(self):
        url = "https://example.test:4387/session/abc"
        status, body = self.bridge.pages("ses_x", {"url": url, "title": "Plan"})

        self.assertEqual(status, 200)
        self.assertEqual(body["page"], url)
        self.assertEqual(body["pages"][0]["url"], url)
        self.assertEqual(body["pages"][0]["title"], "Plan")
        self.assertEqual(
            self.bridge.pages("ses_x", {"url": "https://example.test/nope"})[0], 400)

    def test_delete_clears_channel_card_turn_page_and_cache(self):
        sid = "ses_x"
        self.bridge.set_channel(sid, {"channel": "car"})
        self.bridge.set_card(sid, {"title": "T", "questions": []})
        self.bridge.set_turn(sid, {"id": "turn_1", "state": "done", "answer": "hi"})
        self.bridge.pages(sid, {"url": "https://example.test:4387/session/abc"})
        self.bridge._HISTORY_CACHE[sid] = ((1, 1), [], False)
        self.bridge._TITLE_STATE[sid] = {"pending": True}
        generation = self.bridge._PAGE_GEN.get(sid, 0)

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, "", "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            status, body = self.bridge.delete(sid)

        self.assertEqual((status, body), (200, {"deleted": True}))
        for path in (self.bridge._meta_path(sid), self.bridge._card_path(sid),
                     self.bridge._turn_path(sid), self.bridge._page_path(sid)):
            self.assertFalse(path.exists(), path)
        self.assertNotIn(sid, self.bridge._HISTORY_CACHE)
        self.assertNotIn(sid, self.bridge._TITLE_STATE)
        self.assertGreater(self.bridge._PAGE_GEN.get(sid, 0), generation)

    def test_history_delta_reports_unchanged_and_reset(self):
        # opencode returns newest first; the window hash is over oldest first.
        raw = [
            {"id": "m2", "type": "assistant", "time": {"created": 2},
             "content": [{"type": "text", "text": "hello"}]},
            {"id": "m1", "type": "user", "text": "hi", "time": {"created": 1}},
        ]

        def run(cmd, **kwargs):
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": raw}), "")

        current = self.bridge.history_window_hash(list(reversed(raw)))
        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            status, body = self.bridge.history_delta("ses_x", current, 10)
            self.assertEqual(
                (status, body["changed"], body["messages"]), (200, False, []))
            status, body = self.bridge.history_delta("ses_x", "", 10)

        self.assertEqual(status, 200)
        self.assertTrue(body["changed"])
        self.assertTrue(body["reset"])
        self.assertEqual([m["text"] for m in body["messages"]], ["hi", "hello"])

    def test_say_returns_a_pending_turn_without_the_server(self):
        def run(cmd, **kwargs):
            if cmd[3].endswith("/prompt"):
                return subprocess.CompletedProcess(cmd, 0, json.dumps({"data": {
                    "id": "msg_u", "text": "hello", "time": {"created": 1000}}}), "")
            raise AssertionError(f"unexpected opencode call: {cmd}")

        self.bridge.TURN_GRACE = 0
        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run), \
                unittest.mock.patch.object(self.bridge, "start_turn_monitor"):
            status, body = self.bridge.say("ses_x", {"text": "hello"})

        self.assertEqual(status, 202)
        self.assertTrue(body["pending"])
        self.assertEqual(
            body["user"], {"id": "msg_u", "text": "hello", "time": 1000})

    def test_decision_posts_once_and_rejects_conflict(self):
        self.bridge.card("ses_x", {"title": "T", "questions": [
            {"id": "q1", "label": "Which?", "options": [
                {"id": "a", "label": "A"}, {"id": "b", "label": "B"}]}]})
        seen = []

        def run(cmd, **kwargs):
            seen.append(cmd)
            return subprocess.CompletedProcess(
                cmd, 0, json.dumps({"data": {"id": "msg_u"}}), "")

        with unittest.mock.patch.object(self.bridge.subprocess, "run", side_effect=run):
            status, body = self.bridge.decision(
                "ses_x", {"question": "q1", "option": "a"})
            self.assertEqual((status, body["answers"]), (200, {"q1": "a"}))
            self.assertEqual(len(seen), 1)
            status, _ = self.bridge.decision(
                "ses_x", {"question": "q1", "option": "a"})
            self.assertEqual(status, 200)
            self.assertEqual(len(seen), 1)
            status, _ = self.bridge.decision(
                "ses_x", {"question": "q1", "option": "b"})
            self.assertEqual(status, 409)


class KnowledgeSearchTest(unittest.TestCase):
    def _server(self, name: str):
        spec = importlib.util.spec_from_file_location(
            name, ROOT / "tools" / "mcp" / "server.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def test_search_finds_project_docs(self):
        module = self._server("knowledge_mcp")
        hits = module.search("context card", 3)
        self.assertTrue(hits)
        self.assertIn("docs", hits[0]["path"])

    def test_read_knowledge_only_serves_project_documentation(self):
        module = self._server("knowledge_mcp_read")
        def call(path):
            response = module.answer({
                "jsonrpc": "2.0", "id": 1, "method": "tools/call",
                "params": {"name": "read_knowledge", "arguments": {"path": path}},
            })
            return response["result"]

        self.assertFalse(call("docs/README.md")["isError"])
        self.assertFalse(call(".factory/knowledge/api.md")["isError"])
        for path in (".git/config", "bridge.py", "../etc/passwd", "docs/../bridge.py", "README.md"):
            self.assertTrue(call(path)["isError"], path)

    def test_tool_list(self):
        module = self._server("knowledge_mcp2")
        answer = module.answer({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        names = [t["name"] for t in answer["result"]["tools"]]
        self.assertEqual(names, ["search_knowledge", "read_knowledge"])


class SessionTreeApiTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def test_list_sessions_includes_parent_status_and_running_children(self):
        raw = [
            {"id": "ses_parent", "title": "Run", "agent": "general",
             "time": {"updated": 300, "busy": 10, "idle": 20}},
            {"id": "ses_child_running", "title": "Child 1", "agent": "factory",
             "parentID": "ses_parent",
             "time": {"updated": 200, "busy": 40, "idle": 30}},
            {"id": "ses_child_failed", "title": "Child 2", "agent": "factory",
             "parentID": "ses_parent", "outcome": "failed",
             "time": {"updated": 150, "busy": 10, "idle": 20}},
            {"id": "ses_child_done", "title": "Child 3", "agent": "factory",
             "parentID": "ses_parent", "outcome": "succeeded",
             "time": {"updated": 100, "busy": 10, "idle": 20}},
        ]

        def fake_api(method, path, body=None, timeout=5):
            if method == "GET" and path.split("?")[0] == "/api/session":
                return 200, {"data": raw}
            if path == "/api/session/active":
                raise AssertionError("list sessions must not read the active map")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        sessions = self.bridge.list_sessions(limit=20)
        by_id = {s["id"]: s for s in sessions}
        self.assertEqual(by_id["ses_parent"]["parent_id"], None)
        self.assertEqual(by_id["ses_parent"]["children_running"], 1)
        self.assertEqual(by_id["ses_parent"]["children_count"], 3)
        self.assertEqual(by_id["ses_parent"]["status"], "done")
        self.assertEqual(by_id["ses_child_running"]["parent_id"], "ses_parent")
        self.assertEqual(by_id["ses_child_running"]["status"], "running")
        self.assertEqual(by_id["ses_child_failed"]["status"], "failed")
        self.assertEqual(by_id["ses_child_done"]["status"], "done")
        self.assertEqual(by_id["ses_child_done"]["children_running"], 0)

    def test_running_from_busy_without_active_map_entry(self):
        raw = [
            {"id": "ses_parent", "title": "Run", "agent": "general",
             "time": {"updated": 300, "busy": 10, "idle": 20}},
            {"id": "ses_child", "title": "Child", "agent": "factory",
             "parentID": "ses_parent",
             "time": {"updated": 200, "busy": 40, "idle": 30}},
        ]

        def fake_api(method, path, body=None, timeout=5):
            if method == "GET" and path.split("?")[0] == "/api/session":
                return 200, {"data": raw}
            if path == "/api/session/active":
                raise AssertionError("list sessions must not read the active map")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        by_id = {s["id"]: s for s in self.bridge.list_sessions(limit=20)}
        self.assertEqual(by_id["ses_child"]["status"], "running")
        self.assertEqual(by_id["ses_parent"]["children_running"], 1)
        self.assertEqual(by_id["ses_parent"]["children_count"], 1)
        self.assertEqual(by_id["ses_child"]["children_running"], 0)

    def test_list_sessions_fetches_past_the_newest_fifty(self):
        paths = []
        raw = [
            {"id": "ses_parent", "title": "Run", "agent": "general",
             "time": {"updated": 10000, "busy": 1, "idle": 2}},
            {"id": "ses_child", "title": "Old child", "agent": "factory",
             "parentID": "ses_parent",
             "time": {"updated": 100, "busy": 30, "idle": 20}},
        ]
        raw.extend(
            {"id": f"ses_fill_{i}", "title": f"Fill {i}", "agent": "general",
             "time": {"updated": 9000 - i, "busy": 1, "idle": 2}}
            for i in range(60)
        )

        def fake_api(method, path, body=None, timeout=5):
            paths.append(path)
            if method == "GET" and path.split("?")[0] == "/api/session":
                return 200, {"data": raw}
            if path == "/api/session/active":
                raise AssertionError("list sessions must not read the active map")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        by_id = {s["id"]: s for s in self.bridge.list_sessions(limit=20)}
        self.assertIn("limit=", paths[0])
        self.assertGreaterEqual(int(paths[0].split("limit=")[1].split("&")[0]), 50)
        self.assertEqual(by_id["ses_parent"]["children_running"], 1)
        self.assertEqual(by_id["ses_parent"]["children_count"], 1)

    def test_tree_fetches_children_by_parent_id_immediately(self):
        tree_paths = []

        def fake_api(method, path, body=None, timeout=5):
            tree_paths.append(path)
            if path == "/api/session/ses_parent":
                return 200, {"data": {
                    "id": "ses_parent", "title": "Run", "agent": "general",
                    "time": {"updated": 300, "busy": 10, "idle": 20},
                }}
            if path.startswith("/api/session?parentID=ses_parent"):
                return 200, {"data": [
                    {"id": "ses_child", "title": "Child", "agent": "factory",
                     "parentID": "ses_parent",
                     "time": {"updated": 200, "busy": 40, "idle": 30}},
                ]}
            if "/message" in path:
                raise AssertionError("tree response must not fetch message history")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        status, tree = self.bridge.session_tree(["ses_parent"])
        self.assertEqual(status, 200)
        self.assertEqual(tree["depth_limit"], 1)
        self.assertEqual(tree["session"]["id"], "ses_parent")
        self.assertEqual(tree["session"]["children_running"], 1)
        self.assertEqual(tree["session"]["children_count"], 1)
        self.assertEqual([c["id"] for c in tree["children"]], ["ses_child"])
        self.assertEqual(tree["children"][0]["status"], "running")
        self.assertEqual(tree["children"][0]["agent"], "factory")
        self.assertNotIn("tool_calls", tree)
        self.assertTrue(any(
            p.startswith("/api/session?parentID=ses_parent") for p in tree_paths
        ))
        self.assertNotIn("/api/session/active", tree_paths)

    def test_tree_derives_blank_child_titles_in_parallel(self):
        children = ["ses_child_a", "ses_child_b"]
        barrier = threading.Barrier(len(children), timeout=5)

        def fake_api(method, path, body=None, timeout=5):
            if method == "GET" and path == "/api/session/ses_parent":
                return 200, {"data": {
                    "id": "ses_parent", "title": "Run", "agent": "general",
                    "time": {"updated": 300},
                }}
            if method == "GET" and path.startswith("/api/session?parentID=ses_parent"):
                return 200, {"data": [
                    {"id": sid, "title": "", "agent": "factory",
                     "parentID": "ses_parent",
                     "time": {"updated": 200 - index}}
                    for index, sid in enumerate(children)
                ]}
            if method == "GET" and "/message?" in path:
                try:
                    barrier.wait()
                except threading.BrokenBarrierError:
                    raise AssertionError("tree child titles ran sequentially")
                sid = path.split("/")[3]
                return 200, {"data": [
                    {"type": "user", "text": f"Plan {sid}",
                     "time": {"created": 100}},
                ]}
            if method == "GET" and path in (f"/api/session/{c}" for c in children):
                return 200, {"data": {
                    "id": path.rsplit("/", 1)[1], "title": "",
                    "agent": "factory", "time": {"updated": 100},
                }}
            if method == "PATCH" and path.startswith("/api/session/"):
                return 200, {"data": {"id": path.rsplit("/", 1)[1]}}
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        status, tree = self.bridge.session_tree(["ses_parent"])
        self.assertEqual(status, 200)
        self.assertEqual(
            [c["title"] for c in tree["children"]],
            [f"Plan {sid}" for sid in children],
        )

    def test_overview_reuses_list_snapshot_for_preview_request(self):
        calls = []
        raw = [
            {"id": "ses_parent", "title": "Run", "agent": "general",
             "time": {"updated": 300, "busy": 10, "idle": 20}},
            {"id": "ses_child", "title": "Child", "agent": "factory",
             "parentID": "ses_parent",
             "time": {"updated": 200, "busy": 40, "idle": 30}},
        ]

        def fake_api(method, path, body=None, timeout=5):
            calls.append(path)
            if path.split("?")[0] == "/api/session":
                return 200, {"data": raw}
            if path == "/api/session/active":
                raise AssertionError("list sessions must not read the active map")
            if "/message" in path:
                return 200, {"data": []}
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        first = self.bridge.session_overview(limit=20, history_limit=0)
        second = self.bridge.session_overview(limit=20, history_limit=1)
        list_calls = [p for p in calls if p.split("?")[0] == "/api/session"]
        self.assertEqual(len(list_calls), 1)
        self.assertEqual(len(first), 2)
        self.assertEqual([s["id"] for s in first], [s["id"] for s in second])
        self.assertEqual(second[0]["children_running"], 1)

    def test_list_snapshot_expires_after_ttl(self):
        calls = []
        raw = [{"id": "ses_x", "title": "Run", "agent": "general",
                "time": {"updated": 100}}]

        def fake_api(method, path, body=None, timeout=5):
            calls.append(path)
            if path.split("?")[0] == "/api/session":
                return 200, {"data": raw}
            if "/message" in path:
                return 200, {"data": []}
            raise AssertionError(f"unexpected opencode call: {path}")

        self.bridge._api = fake_api
        self.bridge.list_sessions(limit=20)
        self.bridge.session_overview(limit=20, history_limit=1)
        list_calls = [
            p for p in calls if p.split("?")[0] == "/api/session"
        ]
        self.assertEqual(len(list_calls), 1)

        with self.bridge._SESSION_SNAPSHOT_LOCK:
            stamp, cached = self.bridge._SESSION_SNAPSHOT
            self.bridge._SESSION_SNAPSHOT = (
                stamp - self.bridge.SESSION_SNAPSHOT_TTL - 1, cached)
        self.bridge.session_overview(limit=20, history_limit=1)
        list_calls = [
            p for p in calls if p.split("?")[0] == "/api/session"
        ]
        self.assertEqual(len(list_calls), 2)

    def test_session_tool_calls_keeps_only_active_or_long_shell_calls(self):
        # opencode returns desc when latest=True; session_history reverses to oldest-first.
        messages_desc = {"data": [
            {"type": "assistant", "time": {"created": 3000}, "content": [
                {"type": "tool", "name": "bash", "id": "call_4",
                 "state": {"status": "completed", "input": {"command": "echo hi"}, "output": "hi\n"},
                 "time": {"created": 3000}},
            ]},
            {"type": "assistant", "time": {"created": 2000}, "content": [
                {"type": "tool", "name": "shell", "id": "call_3",
                 "state": {"status": "completed", "input": {"command": "pytest -q"},
                           "content": [{"type": "text", "text": "ok\n"}]},
                 "time": {"created": 2000, "ran": 2000, "completed": 9000}},
            ]},
            {"type": "assistant", "time": {"created": 1000}, "content": [
                {"type": "tool", "name": "shell", "id": "call_1",
                 "state": {"status": "running", "input": {"command": "sleep 5"}, "output": ""}},
                {"type": "tool", "name": "read", "id": "call_2",
                 "state": {"status": "completed", "input": {"path": "x"}, "output": "ok"}},
            ]},
        ]}

        def fake_api(method, path, body=None, timeout=5):
            if method == "GET" and "/message" in path:
                return 200, messages_desc
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        calls = self.bridge.session_tool_calls("ses_x")
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[0]["command"], "sleep 5")
        self.assertEqual(calls[0]["status"], "running")
        self.assertEqual(calls[1]["command"], "pytest -q")
        self.assertEqual(calls[1]["status"], "completed")
        self.assertEqual(calls[1]["output"], "ok\n")
        self.assertEqual(calls[1]["time"], 2000)


class SessionDetailRouteTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

        class QuietHandler(self.bridge.Handler):
            def log_message(self, fmt, *args):
                pass

        self.server = self.bridge.ThreadingHTTPServer(
            ("127.0.0.1", 0), QuietHandler, bridge=self.bridge)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def _get(self, path: str):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}{path}") as res:
                return res.status, json.loads(res.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def test_session_tree_route_returns_children_without_history(self):
        def fake_api(method, path, body=None, timeout=5):
            if path == "/api/session/ses_parent":
                return 200, {"data": {
                    "id": "ses_parent", "title": "Run", "agent": "general",
                    "time": {"updated": 300, "busy": 1, "idle": 2},
                }}
            if path.startswith("/api/session?parentID=ses_parent"):
                return 200, {"data": [
                    {"id": "ses_child", "title": "Child", "agent": "factory",
                     "parentID": "ses_parent",
                     "time": {"updated": 200, "busy": 30, "idle": 20}},
                ]}
            if "/message" in path:
                raise AssertionError("tree route must not fetch message history")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        status, body = self._get("/sessions/ses_parent/tree")
        self.assertEqual(status, 200)
        self.assertEqual(body["depth_limit"], 1)
        self.assertEqual(body["session"]["id"], "ses_parent")
        self.assertEqual(body["session"]["children_running"], 1)
        self.assertEqual(body["session"]["children_count"], 1)
        self.assertEqual(body["children"][0]["id"], "ses_child")
        self.assertEqual(body["children"][0]["status"], "running")
        self.assertNotIn("tool_calls", body)

    def test_session_tools_route_returns_shell_calls(self):
        def fake_api(method, path, body=None, timeout=5):
            if "/api/session/ses_child/message" in path:
                return 200, {"data": [
                    {"type": "assistant", "time": {"created": 1000}, "content": [
                        {"type": "tool", "name": "shell", "id": "call_1",
                         "state": {"status": "running", "input": {"command": "pytest -q"}, "output": ""}},
                    ]},
                ]}
            if path == "/api/session/active":
                raise AssertionError("tools route must not read the active map")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        status, body = self._get("/sessions/ses_child/tools")
        self.assertEqual(status, 200)
        self.assertEqual(len(body["tool_calls"]), 1)
        self.assertEqual(body["tool_calls"][0]["command"], "pytest -q")
        self.assertEqual(body["tool_calls"][0]["status"], "running")

    def test_session_detail_returns_children_and_tool_calls(self):
        def fake_api(method, path, body=None, timeout=5):
            if method == "GET" and path == "/api/session/ses_parent":
                return 200, {"data": {"id": "ses_parent", "title": "Run", "agent": "general",
                                      "time": {"updated": 300, "busy": 1, "idle": 2}}}
            if method == "GET" and path.startswith("/api/session?parentID=ses_parent"):
                return 200, {"data": [
                    {"id": "ses_child", "title": "Child", "agent": "factory",
                     "parentID": "ses_parent",
                     "time": {"updated": 200, "busy": 30, "idle": 20}},
                ]}
            if method == "GET" and "/api/session/ses_parent/message" in path:
                return 200, {"data": [
                    {"type": "assistant", "time": {"created": 1000}, "content": [
                        {"type": "tool", "name": "shell", "id": "call_1",
                         "state": {"status": "running", "input": {"command": "pytest -q"}, "output": ""}},
                    ]},
                ]}
            if path == "/api/session/active":
                raise AssertionError("detail route must not read the active map")
            return 404, {"error": "not found"}

        self.bridge._api = fake_api
        status, body = self._get("/sessions/ses_parent")
        self.assertEqual(status, 200)
        self.assertEqual(body["id"], "ses_parent")
        self.assertEqual(body["parent_id"], None)
        self.assertEqual(body["status"], "done")
        self.assertEqual(body["children_running"], 1)
        self.assertEqual(body["children_count"], 1)
        self.assertEqual(len(body["tool_calls"]), 1)
        self.assertEqual(body["tool_calls"][0]["command"], "pytest -q")
        self.assertEqual(body["tool_calls"][0]["status"], "running")


class BridgeProtocolFixtureTest(unittest.TestCase):
    FIXTURES = ROOT / "fixtures" / "bridge"

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bridge = _load_bridge(Path(self.tmp.name))

    def tearDown(self):
        self.tmp.cleanup()

    def _fixture(self, name):
        return json.loads((self.FIXTURES / name).read_text(encoding="utf-8"))

    def _assert_messages_match_bridge(self, messages):
        for message in messages:
            with self.subTest(text=message["text"]):
                self.assertEqual(
                    self.bridge.message_page(message["text"]),
                    message.get("page"),
                )

    def test_lavish_url_fixtures_match_bridge(self):
        fixture = self._fixture("lavish-urls.json")
        for case in fixture["cases"]:
            with self.subTest(text=case["text"]):
                self.assertEqual(
                    self.bridge.extract_lavish_urls(case["text"]),
                    case["urls"],
                )
                expected_page = case["urls"][-1] if case["urls"] else None
                self.assertEqual(self.bridge.message_page(case["text"]), expected_page)
        for url in fixture["valid"]:
            with self.subTest(valid=url):
                self.assertTrue(self.bridge.is_lavish_url(url))
        for url in fixture["invalid"]:
            with self.subTest(invalid=url):
                self.assertFalse(self.bridge.is_lavish_url(url))

    def test_wire_fixtures_match_bridge_shapes(self):
        expected = {
            "car-page.json",
            "decision-card.json",
            "history-older.json",
            "history-reset.json",
            "history-tail.json",
            "lavish-urls.json",
            "messages.json",
            "models.json",
            "pending-turn.json",
            "reply.json",
            "session-with-pages.json",
        }
        self.assertEqual(
            {path.name for path in self.FIXTURES.glob("*.json")},
            expected,
        )

        self._assert_messages_match_bridge(self._fixture("messages.json")["messages"])

        session = self._fixture("session-with-pages.json")["sessions"][0]
        self._assert_messages_match_bridge(session["messages"])
        self.assertTrue(all(
            self.bridge.is_lavish_url(page["url"]) for page in session["pages"]
        ))
        self.assertEqual(session["page"], session["pages"][-1]["url"])

        self._assert_messages_match_bridge(self._fixture("history-tail.json")["messages"])
        self._assert_messages_match_bridge(self._fixture("history-reset.json")["messages"])
        self._assert_messages_match_bridge(self._fixture("history-older.json")["messages"])

        reply = self._fixture("reply.json")
        self.assertEqual(self.bridge.message_page(reply["answer"]), reply["page"])
        self.assertEqual(self.bridge.message_page(reply["user"]["text"]),
                         reply["user"]["page"])

        card = self._fixture("decision-card.json")
        self.assertEqual(self.bridge.set_card("ses_fixture", card), card)
        self.assertEqual(self.bridge.get_card("ses_fixture"), card)

        car = self._fixture("car-page.json")
        self.assertEqual(
            self.bridge.lavish_html_to_car_page(car["html"], car["url"]),
            car["page"],
        )

        models = self._fixture("models.json")["models"]
        self.assertTrue(models)
        for model in models:
            with self.subTest(model=model["id"]):
                self.assertTrue(model["id"])
                self.assertTrue(model["providerID"])
                self.assertIsInstance(model["variants"], list)
                self.assertIsInstance(model["enabled"], bool)

        turn = self._fixture("pending-turn.json")
        self.assertTrue(turn["pending"])
        self.assertTrue(turn["activity"]["tool"])


if __name__ == "__main__":
    unittest.main()
