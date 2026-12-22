package vn.uit.healthos.feature.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.R

class BodyGoalsValidationTest {

    @Test
    fun blankGoalsMeanUseTheDefaults() {
        val (values, error) = BodyGoalsForm(weightKg = "62,5", heightCm = "170").validate()

        assertNull(error)
        assertEquals(62.5, values!!.weightKg!!, 0.0001)
        assertNull(values.stepGoal)
        assertNull(values.waterGoalMl)
    }

    @Test
    fun goalsOutsideTheirRangeAreRejected() {
        assertEquals(R.string.body_goals_error_steps, BodyGoalsForm(stepGoal = "200").validate().second)
        assertEquals(R.string.body_goals_error_water, BodyGoalsForm(waterGoalMl = "9000").validate().second)
        assertEquals(R.string.body_goals_error_weight, BodyGoalsForm(weightKg = "5").validate().second)
    }

    @Test
    fun textThatIsNotANumberIsRejected() {
        assertEquals(R.string.body_goals_error_number, BodyGoalsForm(heightCm = "1.7.0").validate().second)
    }
}
