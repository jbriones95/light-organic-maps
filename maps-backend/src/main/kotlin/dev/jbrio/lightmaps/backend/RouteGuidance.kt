package dev.jbrio.lightmaps.backend

import app.organicmaps.sdk.routing.CarDirection
import app.organicmaps.sdk.routing.PedestrianDirection
import app.organicmaps.sdk.routing.RoutingInfo
import java.util.Locale

/** Converts native routing guidance into Light Maps instructions. */
internal object RouteGuidance {
    fun instructionSignature(info: RoutingInfo, title: String): String = "$title|${info.exitNum}"

    fun isArrivalTitle(title: String): Boolean = title.contains("arriv", ignoreCase = true)

    fun instructionTitle(info: RoutingInfo, profile: RouteProfile): String {
        val lead: String
        val exit: Int = info.exitNum
        if (profile == RouteProfile.Walk) {
            lead = when (info.pedestrianDirection) {
                PedestrianDirection.NoTurn, PedestrianDirection.GoStraight -> "Continue straight"
                PedestrianDirection.TurnLeft -> "Turn left"
                PedestrianDirection.TurnRight -> "Turn right"
                PedestrianDirection.ReachedYourDestination -> "You have arrived"
            }
        } else {
            lead = carDirectionLabel(info.carDirection, exit)
        }
        val street = info.nextStreet?.trim().orEmpty()
        val arrived = isArrivedInfo(info, profile)
        return when {
            arrived -> "You have arrived"
            street.isNotEmpty() && !lead.startsWith("Enter ") && !lead.startsWith("Exit ") && !lead.startsWith("Stay ") ->
                "$lead onto $street"
            street.isNotEmpty() -> "$lead toward $street"
            else -> lead
        }
    }

    fun isArrivedInfo(info: RoutingInfo, profile: RouteProfile): Boolean =
        if (profile == RouteProfile.Walk) {
            info.pedestrianDirection == PedestrianDirection.ReachedYourDestination
        } else {
            info.carDirection == CarDirection.ReachedYourDestination
        }

    fun guidanceFor(info: RoutingInfo, profile: RouteProfile): Pair<RouteInstruction, RouteInstruction?> {
        val imperial = usesImperialUnits(Locale.getDefault())
        val arrived = isArrivedInfo(info, profile)
        val title = instructionTitle(info, profile)
        val distance = distanceToMeters(info.distToTurn) ?: -1.0
        val detail = when {
            arrived -> "Destination reached"
            distance >= 0 -> "in ${formatDistanceMeters(distance, imperial)}"
            else -> info.currentStreet.orEmpty()
        }
        val primary = RouteInstruction(title, detail, maneuverFor(info, profile))
        val next = if (info.hasNextNextTurn()) {
            val nextLead = carDirectionLabel(info.nextCarDirection, info.exitNum)
            val nextStreet = info.nextNextStreet?.trim().orEmpty()
            val nextTitle = if (nextStreet.isNotEmpty()) "$nextLead onto $nextStreet" else nextLead
            RouteInstruction(nextTitle, "", carManeuver(info.nextCarDirection))
        } else null
        return primary to next
    }

    fun maneuverFor(info: RoutingInfo, profile: RouteProfile): RouteManeuver =
        if (profile == RouteProfile.Walk) {
            pedestrianManeuver(info.pedestrianDirection)
        } else {
            carManeuver(info.carDirection)
        }

    private fun carManeuver(direction: CarDirection): RouteManeuver = when (direction) {
        CarDirection.NoTurn,
        CarDirection.GoStraight,
        CarDirection.StartAtEndOfStreet,
        -> RouteManeuver.Straight
        CarDirection.TurnRight -> RouteManeuver.Right
        CarDirection.TurnSharpRight -> RouteManeuver.SharpRight
        CarDirection.TurnSlightRight -> RouteManeuver.SlightRight
        CarDirection.TurnLeft -> RouteManeuver.Left
        CarDirection.TurnSharpLeft -> RouteManeuver.SharpLeft
        CarDirection.TurnSlightLeft -> RouteManeuver.SlightLeft
        CarDirection.UTurnLeft -> RouteManeuver.UTurnLeft
        CarDirection.UTurnRight -> RouteManeuver.UTurnRight
        CarDirection.EnterRoundAbout,
        CarDirection.LeaveRoundAbout,
        CarDirection.StayOnRoundAbout,
        -> RouteManeuver.Roundabout
        CarDirection.ReachedYourDestination -> RouteManeuver.Arrival
        CarDirection.ExitHighwayToLeft -> RouteManeuver.SlightLeft
        CarDirection.ExitHighwayToRight -> RouteManeuver.SlightRight
    }

    private fun pedestrianManeuver(direction: PedestrianDirection): RouteManeuver = when (direction) {
        PedestrianDirection.NoTurn,
        PedestrianDirection.GoStraight,
        -> RouteManeuver.Straight
        PedestrianDirection.TurnLeft -> RouteManeuver.Left
        PedestrianDirection.TurnRight -> RouteManeuver.Right
        PedestrianDirection.ReachedYourDestination -> RouteManeuver.Arrival
    }

    private fun carDirectionLabel(direction: CarDirection, exitNum: Int): String = when (direction) {
        CarDirection.NoTurn -> "Continue"
        CarDirection.GoStraight -> "Continue straight"
        CarDirection.TurnRight -> "Turn right"
        CarDirection.TurnSharpRight -> "Sharp right"
        CarDirection.TurnSlightRight -> "Slight right"
        CarDirection.TurnLeft -> "Turn left"
        CarDirection.TurnSharpLeft -> "Sharp left"
        CarDirection.TurnSlightLeft -> "Slight left"
        CarDirection.UTurnLeft, CarDirection.UTurnRight -> "Make a U-turn"
        CarDirection.EnterRoundAbout -> "Enter the roundabout"
        CarDirection.LeaveRoundAbout -> if (exitNum > 0) "Exit the roundabout at exit $exitNum" else "Exit the roundabout"
        CarDirection.StayOnRoundAbout -> "Stay on the roundabout"
        CarDirection.StartAtEndOfStreet -> "Continue"
        CarDirection.ReachedYourDestination -> "You have arrived"
        CarDirection.ExitHighwayToLeft -> "Exit left"
        CarDirection.ExitHighwayToRight -> "Exit right"
    }
}
