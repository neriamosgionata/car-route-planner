package com.mg4.routeplanner.car

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session

class PlannerSession : Session() {

    override fun onCreateScreen(intent: Intent): Screen = MapScreen(carContext)
}
