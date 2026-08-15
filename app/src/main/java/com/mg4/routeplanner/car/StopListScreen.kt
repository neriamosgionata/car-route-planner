package com.mg4.routeplanner.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarText
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.mg4.routeplanner.route.PlanResult

/**
 * Lists the planned charging stops. Selecting one navigates there directly.
 */
class StopListScreen(
    carContext: CarContext,
    private val plan: PlanResult,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        if (plan.stops.isEmpty()) {
            return androidx.car.app.model.MessageTemplate.Builder(
                CarText.create("No charging stops needed for this route.")
            )
                .setHeaderAction(Action.BACK)
                .build()
        }
        val builder = ItemList.Builder()
        var priorChargeMin = 0.0
        plan.stops.forEachIndexed { index, stop ->
            // arrivalMinutes is drive time only: add charging time at earlier stops
            val eta = java.time.LocalTime.now()
                .plusMinutes(stop.arrivalMinutes.toLong() + priorChargeMin.toLong())
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            val text = "${stop.name}\n" +
                "Arrive ${(stop.arrivalSoc * 100).toInt()}% · charge ${stop.chargeKwh.toInt()} kWh " +
                "(${(stop.chargeMinutes).toInt()} min @ ${stop.powerKw.toInt()} kW) · " +
                "at ${stop.distanceFromStartKm.toInt()} km · ETA $eta"
            builder.addItem(
                Row.Builder()
                    .setTitle(stop.name)
                    .addText(CarText.create(text))
                    .setOnClickListener {
                        screenManager.push(NavScreen(carContext))
                    }
                    .build()
            )
            priorChargeMin += stop.chargeMinutes
        }

        return ListTemplate.Builder()
            .setTitle("Charging stops (${plan.stops.size})")
            .setHeaderAction(Action.BACK)
            .setSingleList(builder.build())
            .build()
    }
}
