package app.callift

import android.content.Context
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyDescription
import org.json.JSONArray
import org.json.JSONObject

/**
 * Meal photo recognition with Claude, using the user's own Anthropic API key.
 * The key lives only in a private preferences file that is excluded from backups (see res/xml/backup_rules.xml),
 * never in the page's data, exports or GitHub.
 */
object AiFood {
    private const val MODEL = "claude-opus-5-5"
    private fun sp(c: Context) = c.getSharedPreferences("callift_secret", Context.MODE_PRIVATE)

    fun key(c: Context): String? = sp(c).getString("anthropic_key", null)
    fun setKey(c: Context, k: String?) = sp(c).edit().apply { if (k.isNullOrBlank()) remove("anthropic_key") else putString("anthropic_key", k.trim()) }.apply()

    data class FoodItem(
        @param:JsonProperty("name") @get:JsonProperty("name") @get:JsonPropertyDescription("Short food name in English, e.g. 'Roasted peanuts'")
        val name: String,
        @param:JsonProperty("grams") @get:JsonProperty("grams") @get:JsonPropertyDescription("Estimated weight of this item on the plate, in grams")
        val grams: Double,
        @param:JsonProperty("kcal") @get:JsonProperty("kcal") @get:JsonPropertyDescription("Calories for that amount")
        val kcal: Double,
        @param:JsonProperty("protein") @get:JsonProperty("protein") @get:JsonPropertyDescription("Protein in grams for that amount")
        val protein: Double,
        @param:JsonProperty("carbs") @get:JsonProperty("carbs") @get:JsonPropertyDescription("Carbohydrates in grams for that amount")
        val carbs: Double,
        @param:JsonProperty("fat") @get:JsonProperty("fat") @get:JsonPropertyDescription("Fat in grams for that amount")
        val fat: Double,
        @param:JsonProperty("confidence") @get:JsonProperty("confidence") @get:JsonPropertyDescription("How sure you are what this item is: high, medium or low")
        val confidence: String,
    )

    data class FoodGuess(
        @param:JsonProperty("items") @get:JsonProperty("items") @get:JsonPropertyDescription("Each distinct food or drink visible. Empty if the photo shows no food.")
        val items: List<FoodItem>,
        @param:JsonProperty("note") @get:JsonProperty("note") @get:JsonPropertyDescription("One short sentence for the user, e.g. what made the estimate uncertain. Empty if nothing to add.")
        val note: String,
    )

    private const val SYSTEM = "You estimate nutrition from meal photos for a calorie-tracking app. " +
        "Identify each distinct food or drink in the photo and estimate the portion actually shown, in grams, " +
        "using visual cues such as plate, cutlery, hand or packaging size. Give calories and macros for that portion " +
        "using typical nutrition values. If a package label is readable, prefer its values. " +
        "Do not invent items you cannot see. If the photo shows no food, return no items and say so in the note."

    /** Sends one JPEG (base64, no data: prefix). Returns JSON for the page: {items:[...], note} or {error}. */
    fun recognize(c: Context, jpegB64: String): JSONObject {
        val key = key(c) ?: return JSONObject().put("error", "nokey")
        return try {
            val client = AnthropicOkHttpClient.builder().apiKey(key).build()
            val params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(16000L)
                .system(SYSTEM)
                .addUserMessageOfContentBlockParams(
                    listOf(
                        ContentBlockParam.ofImage(
                            ImageBlockParam.builder()
                                .source(Base64ImageSource.builder().data(jpegB64).mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).build())
                                .build()
                        ),
                        ContentBlockParam.ofText(TextBlockParam.builder().text("What food is in this photo, and how much?").build())
                    )
                )
                .outputConfig(FoodGuess::class.java)
                .build()
            val resp = client.messages().create(params)
            if (resp.stopReason().orElse(null) == StopReason.REFUSAL) return JSONObject().put("error", "refused")
            val guess = resp.content().firstNotNullOfOrNull { b -> b.text().orElse(null)?.text() }
                ?: return JSONObject().put("error", "empty")
            val arr = JSONArray()
            guess.items.take(12).forEach { i ->
                arr.put(
                    JSONObject().put("n", i.name.take(60)).put("g", i.grams).put("c", i.kcal)
                        .put("p", i.protein).put("k", i.carbs).put("f", i.fat).put("conf", i.confidence)
                )
            }
            JSONObject().put("items", arr).put("note", guess.note.take(200))
        } catch (e: UnauthorizedException) {
            JSONObject().put("error", "badkey")
        } catch (e: PermissionDeniedException) {
            JSONObject().put("error", "badkey")
        } catch (e: RateLimitException) {
            JSONObject().put("error", "busy")
        } catch (e: BadRequestException) {
            JSONObject().put("error", if ((e.message ?: "").contains("credit", ignoreCase = true)) "credits" else "failed")
        } catch (e: AnthropicServiceException) {
            JSONObject().put("error", if (e.statusCode() == 402) "credits" else "busy")
        } catch (e: AnthropicIoException) {
            JSONObject().put("error", "offline")
        } catch (e: Exception) {
            JSONObject().put("error", "failed")
        }
    }

    // ----- Nutrition label reading, for barcodes the free database doesn't know -----

    data class LabelInfo(
        @param:JsonProperty("found") @get:JsonProperty("found") @get:JsonPropertyDescription("True if a nutrition facts table is readable in the photo")
        val found: Boolean,
        @param:JsonProperty("name") @get:JsonProperty("name") @get:JsonPropertyDescription("Product name as printed on the package, short. Empty if not visible.")
        val name: String,
        @param:JsonProperty("kcal_100g") @get:JsonProperty("kcal_100g") @get:JsonPropertyDescription("Energy in kcal per 100 g (or 100 ml)")
        val kcal100: Double,
        @param:JsonProperty("protein_100g") @get:JsonProperty("protein_100g") @get:JsonPropertyDescription("Protein in grams per 100 g (or 100 ml)")
        val protein100: Double,
        @param:JsonProperty("carbs_100g") @get:JsonProperty("carbs_100g") @get:JsonPropertyDescription("Total carbohydrates in grams per 100 g (or 100 ml)")
        val carbs100: Double,
        @param:JsonProperty("fat_100g") @get:JsonProperty("fat_100g") @get:JsonPropertyDescription("Total fat in grams per 100 g (or 100 ml)")
        val fat100: Double,
        @param:JsonProperty("serving_g") @get:JsonProperty("serving_g") @get:JsonPropertyDescription("Serving or package size in grams if printed, else 0")
        val servingGrams: Double,
        @param:JsonProperty("note") @get:JsonProperty("note") @get:JsonPropertyDescription("One short sentence if something was unclear, else empty")
        val note: String,
    )

    private const val LABEL_SYSTEM = "You read nutrition facts tables from photos of food packaging for a calorie-tracking app. " +
        "Labels may be in Hebrew, English or other languages (Hebrew: אנרגיה/קלוריות = energy, חלבונים = protein, " +
        "פחמימות = carbohydrates, שומנים = fat, ל-100 גרם = per 100 g). Report values per 100 g or 100 ml. " +
        "If only per-serving values are printed, convert them using the printed serving size. " +
        "If energy is given only in kJ, convert to kcal (divide by 4.184). Copy numbers exactly; do not guess values that are not printed. " +
        "If no nutrition table is readable, set found to false and use 0 for the numbers."

    /** Reads a nutrition label photo. Returns {found, n, c, p, k, f, sv, note} per 100 g, or {error}. */
    fun label(c: Context, jpegB64: String): JSONObject {
        val key = key(c) ?: return JSONObject().put("error", "nokey")
        return try {
            val client = AnthropicOkHttpClient.builder().apiKey(key).build()
            val params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(16000L)
                .system(LABEL_SYSTEM)
                .addUserMessageOfContentBlockParams(
                    listOf(
                        ContentBlockParam.ofImage(
                            ImageBlockParam.builder()
                                .source(Base64ImageSource.builder().data(jpegB64).mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).build())
                                .build()
                        ),
                        ContentBlockParam.ofText(TextBlockParam.builder().text("Read the nutrition values from this package.").build())
                    )
                )
                .outputConfig(LabelInfo::class.java)
                .build()
            val resp = client.messages().create(params)
            if (resp.stopReason().orElse(null) == StopReason.REFUSAL) return JSONObject().put("error", "refused")
            val l = resp.content().firstNotNullOfOrNull { b -> b.text().orElse(null)?.text() }
                ?: return JSONObject().put("error", "empty")
            JSONObject().put("found", l.found).put("n", l.name.take(60)).put("c", l.kcal100).put("p", l.protein100)
                .put("k", l.carbs100).put("f", l.fat100).put("sv", l.servingGrams).put("note", l.note.take(200))
        } catch (e: UnauthorizedException) {
            JSONObject().put("error", "badkey")
        } catch (e: PermissionDeniedException) {
            JSONObject().put("error", "badkey")
        } catch (e: RateLimitException) {
            JSONObject().put("error", "busy")
        } catch (e: BadRequestException) {
            JSONObject().put("error", if ((e.message ?: "").contains("credit", ignoreCase = true)) "credits" else "failed")
        } catch (e: AnthropicServiceException) {
            JSONObject().put("error", if (e.statusCode() == 402) "credits" else "busy")
        } catch (e: AnthropicIoException) {
            JSONObject().put("error", "offline")
        } catch (e: Exception) {
            JSONObject().put("error", "failed")
        }
    }
}
