package mx.com.nexusio.fly.drone.settings

/**
 * Qué ajustes de la restauración pendiente cubre un campo de Ajustes. Cuando el piloto guarda un valor, esos ids dejan
 * de estar pendientes: la restauración no debe pisar lo que el piloto acaba de elegir.
 */
object FieldRestoreIds {
    private val DIRECTIONS = listOf("up", "down", "horizontal")

    /** [value]: el valor que se escribió (solo importa en AVOID_TYPE: BRAKE además activa las tres direcciones). */
    fun of(field: Field, value: Any?): Set<String> = when (field) {
        Field.HEIGHT_LIMIT -> setOf(SettingIds.HEIGHT_LIMIT)
        Field.DISTANCE_LIMIT_ENABLED -> setOf(SettingIds.DISTANCE_LIMIT_ENABLED)
        Field.DISTANCE_LIMIT -> setOf(SettingIds.DISTANCE_LIMIT)
        Field.RTH_HEIGHT -> setOf(SettingIds.RTH_HEIGHT)
        Field.FAILSAFE -> setOf(SettingIds.FAILSAFE)
        Field.AVOID_TYPE ->
            if (value == "BRAKE") setOf(SettingIds.AVOID_TYPE) + DIRECTIONS.map { SettingIds.avoidEnabled(it) }
            else setOf(SettingIds.AVOID_TYPE)
        Field.AVOID_H_BRAKE -> setOf(SettingIds.avoidBraking("horizontal"))
        Field.AVOID_H_WARN -> setOf(SettingIds.avoidWarning("horizontal"))
        Field.AVOID_UP_BRAKE -> setOf(SettingIds.avoidBraking("up"))
        Field.AVOID_UP_WARN -> setOf(SettingIds.avoidWarning("up"))
        Field.AVOID_DOWN_BRAKE -> setOf(SettingIds.avoidBraking("down"))
        Field.AVOID_DOWN_WARN -> setOf(SettingIds.avoidWarning("down"))
        Field.BATTERY_LOW, Field.BATTERY_SERIOUS -> emptySet()
    }
}
