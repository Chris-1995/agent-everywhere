package de.hohlbein.agenteverywhere.car

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.HostValidator
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Template

class AgentEverywhereCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = SessionsScreen(carContext)
    }
}

class SessionsScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template =
        ListTemplate.Builder()
            .setTitle("Sessions")
            .setLoading(true)
            .build()
}
