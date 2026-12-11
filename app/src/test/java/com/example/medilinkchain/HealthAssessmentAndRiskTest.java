package com.example.medilinkchain;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/**
 * Unit tests for HealthRiskCalculator and HealthAssessmentEngine deterministic clinical screening logic.
 */
public class HealthAssessmentAndRiskTest {

    @Test
    public void bmiCalculationHandlesValidAndZeroInputs() {
        assertEquals(22.9, HealthRiskCalculator.calculateBmi(70.0, 175.0), 0.01);
        assertEquals("Normal Weight", HealthRiskCalculator.getBmiCategory(22.9));
        assertEquals("Underweight", HealthRiskCalculator.getBmiCategory(17.2));
        assertEquals("Overweight", HealthRiskCalculator.getBmiCategory(27.5));
        assertEquals("Higher BMI Range", HealthRiskCalculator.getBmiCategory(32.0));

        assertEquals(0.0, HealthRiskCalculator.calculateBmi(70.0, 0.0), 0.001);
        assertEquals(0.0, HealthRiskCalculator.calculateBmi(0.0, 175.0), 0.001);
        assertEquals("Not provided", HealthRiskCalculator.getBmiCategory(0.0));
    }

    @Test
    public void bpAndGlucoseThresholdsClassifiedAccurately() {
        assertEquals("Within expected range", HealthRiskCalculator.getBpStatus(118, 78));
        assertEquals("Elevated reading", HealthRiskCalculator.getBpStatus(120, 78));
        assertEquals("Elevated reading", HealthRiskCalculator.getBpStatus(118, 80));
        assertEquals("Not provided", HealthRiskCalculator.getBpStatus(0, 80));

        assertEquals("Within expected range", HealthRiskCalculator.getGlucoseStatus(95));
        assertEquals("Elevated reading", HealthRiskCalculator.getGlucoseStatus(105));
        assertEquals("Not provided", HealthRiskCalculator.getGlucoseStatus(-1));
    }

    @Test
    public void riskAssessmentBracketsLowerModerateHigher() {
        HealthRiskAssessmentModel low = HealthRiskCalculator.computeAssessment(
                30, "Female", 165, 60, 110, 70, 85, "No", "None", "Moderate", "No");
        assertEquals(HealthRiskCalculator.CAT_LOWER_RISK, low.getRiskCategory());
        assertTrue(low.getRiskScore() <= 1);

        HealthRiskAssessmentModel mod = HealthRiskCalculator.computeAssessment(
                45, "Male", 170, 80, 128, 82, 95, "No", "Occasional", "Moderate", "No");
        assertEquals(HealthRiskCalculator.CAT_MODERATE_RISK, mod.getRiskCategory());
        assertTrue(mod.getRiskScore() >= 2 && mod.getRiskScore() <= 3);

        HealthRiskAssessmentModel high = HealthRiskCalculator.computeAssessment(
                65, "Male", 170, 95, 145, 92, 130, "Yes", "Regular", "Low", "Yes");
        assertEquals(HealthRiskCalculator.CAT_HIGHER_RISK, high.getRiskCategory());
        assertTrue(high.getRiskScore() >= 4);

        List<String> suggestions = HealthRiskCalculator.generatePersonalizedSuggestions(high);
        assertFalse(suggestions.isEmpty());
    }

    @Test
    public void fullHealthAssessmentEngineRespectsDietPreferencesAndConditions() {
        HealthAssessmentModel veganModel = HealthAssessmentEngine.performAssessment(
                "Test Patient", 42, "Female", 162, 68, "Moderate",
                138, 88, 118, 155, "Diabetes", "Vegan", "Manage Blood Sugar");

        assertEquals("Test Patient", veganModel.getPatientName());
        assertTrue(veganModel.getBmi() > 25.0);
        assertEquals("Overweight", veganModel.getBmiCategory());
        assertTrue(veganModel.getDailyPlanBreakfast().contains("soy/almond milk"));
        assertTrue(veganModel.getFoodsToLimit().stream().anyMatch(f -> f.contains("Excess sodium")));
        assertTrue(veganModel.getFoodsToLimit().stream().anyMatch(f -> f.contains("Refined table sugars")));
    }
}
