package mx.com.nexusio.fly.drone.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsInputTest {
    @Test fun input_intField_parsesInt() =
        assertEquals(ParsedInput.Ok(120), SettingsInput.parseNumber(Field.HEIGHT_LIMIT, " 120 "))

    @Test fun input_intField_decimalRejected() =
        assertEquals(ParsedInput.Invalid(ParsedInput.Reason.NOT_INTEGER), SettingsInput.parseNumber(Field.RTH_HEIGHT, "80.5"))

    @Test fun input_empty_rejected() =
        assertEquals(ParsedInput.Invalid(ParsedInput.Reason.EMPTY), SettingsInput.parseNumber(Field.BATTERY_LOW, "  "))

    @Test fun input_doubleField_parsesDouble() =
        assertEquals(ParsedInput.Ok(2.5), SettingsInput.parseNumber(Field.AVOID_H_BRAKE, "2.5"))

    @Test fun input_doubleField_acceptsComma() =
        assertEquals(ParsedInput.Ok(2.5), SettingsInput.parseNumber(Field.AVOID_UP_WARN, "2,5"))

    @Test fun input_doubleField_integerTextIsDouble() =
        assertEquals(ParsedInput.Ok(16.0), SettingsInput.parseNumber(Field.AVOID_H_WARN, "16"))

    @Test fun input_doubleField_garbageRejected() =
        assertEquals(ParsedInput.Invalid(ParsedInput.Reason.NOT_NUMBER), SettingsInput.parseNumber(Field.AVOID_DOWN_BRAKE, "3..1"))

    @Test fun input_nonNumericField_rejected() =
        assertEquals(ParsedInput.Invalid(ParsedInput.Reason.NOT_NUMBER), SettingsInput.parseNumber(Field.FAILSAFE, "1"))

    @Test fun input_formatDouble() {
        assertEquals("3", SettingsInput.format(3.0))
        assertEquals("2.5", SettingsInput.format(2.5))
        assertEquals("2.35", SettingsInput.format(2.349999))
        assertEquals("120", SettingsInput.format(120))
    }

    @Test fun input_valueOf_states() {
        assertEquals(10, SettingsInput.valueOf(FieldState.Value(10)))
        assertEquals(500, SettingsInput.valueOf(FieldState.Adjusted(600, 500)))
        assertNull(SettingsInput.valueOf(FieldState.Unavailable))
        assertNull(SettingsInput.valueOf(null))
    }

    @Test fun input_errorWithoutValue_keepsPreviousForCrossChecks() =
        assertEquals(FieldState.Value(60), SettingsInput.known(FieldState.Value(60), FieldState.Error("El dron no respondió", null)))

    @Test fun input_errorWithValue_replaces() {
        val err = FieldState.Error("No se pudo confirmar el valor en el dron", 70)
        assertEquals(err, SettingsInput.known(FieldState.Value(60), err))
    }

    @Test fun input_saved_replaces() =
        assertEquals(FieldState.Saved(70), SettingsInput.known(FieldState.Value(60), FieldState.Saved(70)))
}
