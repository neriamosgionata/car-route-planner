package com.mg4.routeplanner.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.TravelEstimate
import com.mg4.routeplanner.RouteState
import java.time.ZonedDateTime

/**
 * Navigation screen. Turn-by-turn guidance template driven by the plan.
 * NOTE: maneuver steps require a NavigationInfo implementation (host-side);
 * this scaffold renders destination travel estimate + action strip.
 */
class NavScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val plan = RouteState.plan

        if (plan == null) {
            finish()
            return MessageTemplate.Builder(CarText.create("No active route"))
                .setHeaderAction(Action.APP_ICON)
                .build()
        }

        // durationMinutes already includes all charging time
        val totalMinutes = plan.durationMinutes
        val estimate = TravelEstimate.Builder(
            Distance.create(plan.distanceKm * 1000.0, Distance.UNIT_METERS),
            ZonedDateTime.now().plusSeconds((totalMinutes * 60).toLong())
        )
            .setRemainingTimeSeconds((totalMinutes * 60).toLong())
            .setTripText(CarText.create("Arrival ${"%.0f".format(plan.arrivalSoc * 100)}% SoC"))
            .build()

        return NavigationTemplate.Builder()
            .setDestinationTravelEstimate(estimate)
            .setBackgroundColor(CarColor.DEFAULT)
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle("End")
                            .setOnClickListener {
                                RouteState.navigating = false
                                screenManager.popToRoot()
                            }
                            .build()
                    )
                    .build()
            )
            .build()
    }
}
