package com.cardpicker.app

import com.cardpicker.app.ai.CardRecommendationEngine
import com.cardpicker.app.data.model.CardCatalogDto
import com.cardpicker.app.location.PlaceCandidate
import com.cardpicker.app.location.PlaceResolution
import com.cardpicker.app.location.PlacesRepository
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPickerUnitTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `disambiguatePlaces returns Empty when no candidates`() {
        val result = PlacesRepository.disambiguatePlaces(emptyList())
        assertEquals(PlaceResolution.Empty, result)
    }

    @Test
    fun `disambiguatePlaces returns SingleMerchant for single non-mall venue`() {
        val cafe = PlaceCandidate("1", "Blue Bottle Coffee", "coffee_shop", listOf("coffee_shop", "cafe"), "123 Main St", 12)
        val result = PlacesRepository.disambiguatePlaces(listOf(cafe))
        assertEquals(PlaceResolution.SingleMerchant(cafe, listOf(cafe)), result)
    }

    @Test
    fun `disambiguatePlaces triggers picker when shopping_mall is present`() {
        val mall = PlaceCandidate("1", "Westfield Mall", "shopping_mall", listOf("shopping_mall"), "Market St", 5)
        val store = PlaceCandidate("2", "lululemon", "clothing_store", listOf("clothing_store"), "Suite 102", 18)
        val result = PlacesRepository.disambiguatePlaces(listOf(mall, store))
        assertTrue(result is PlaceResolution.NeedsDisambiguation)
        val picker = result as PlaceResolution.NeedsDisambiguation
        assertEquals(listOf(store), picker.candidates)
    }

    @Test
    fun `disambiguatePlaces triggers picker when more than 2 retail or dining venues`() {
        val p1 = PlaceCandidate("1", "Sweetgreen", "restaurant", listOf("restaurant"), "A St", 10)
        val p2 = PlaceCandidate("2", "Chipotle", "restaurant", listOf("restaurant"), "A St", 15)
        val p3 = PlaceCandidate("3", "Starbucks", "cafe", listOf("cafe"), "A St", 22)
        val result = PlacesRepository.disambiguatePlaces(listOf(p1, p2, p3))
        assertTrue(result is PlaceResolution.NeedsDisambiguation)
        assertEquals(3, (result as PlaceResolution.NeedsDisambiguation).candidates.size)
    }

    @Test
    fun `buildPrompt includes compact cards json and merchant context`() {
        val merchant = PlaceCandidate("1", "lululemon", "clothing_store", listOf("clothing_store", "store"), "100 Main St", 8)
        val prompt = CardRecommendationEngine.buildPrompt("[{\"id\":\"amex_platinum\"}]", merchant)
        assertTrue(prompt.contains("Chase Sapphire Preferred"))
        assertTrue(prompt.contains("amex_platinum"))
        assertTrue(prompt.contains("Name: lululemon"))
        assertTrue(prompt.contains("clothing_store, store"))
        assertTrue(prompt.contains("Address/Area: 100 Main St"))
    }

    @Test
    fun `seed json schema parses cleanly`() {
        val sample = """
            {
              "schema_version": 1,
              "updated_at": "2026-12-21",
              "cards": [
                {
                  "id": "chase_sapphire_preferred",
                  "name": "Chase Sapphire Preferred",
                  "base_rate": "1x",
                  "multipliers": [{ "category": "dining_takeout_delivery", "rate": "3x" }],
                  "credits": []
                }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString<CardCatalogDto>(sample)
        assertEquals(1, parsed.schemaVersion)
        assertEquals(1, parsed.cards.size)
        assertEquals("3x", parsed.cards.first().multipliers.first().rate)
    }
}
