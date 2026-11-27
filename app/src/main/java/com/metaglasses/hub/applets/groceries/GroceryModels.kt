package com.metaglasses.hub.applets.groceries

import com.google.gson.annotations.SerializedName

data class GroceryItem(
    val id: String,
    val text: String,
    val checked: Boolean,
    val aisle: String,
    @SerializedName("aisle_order") val aisleOrder: Int = 99,
    @SerializedName("sort_order") val sortOrder: Int = 0
)

data class AisleGroup(
    val name: String,
    val order: Int,
    @SerializedName("unchecked_count") val uncheckedCount: Int,
    @SerializedName("total_count") val totalCount: Int,
    val items: List<GroceryItem>
)

data class GroceryListPayload(
    @SerializedName("list_id") val listId: String = "",
    val title: String = "Grocery List",
    val mode: String = "demo_local",
    @SerializedName("synced_at") val syncedAt: String = "",
    @SerializedName("total_count") val totalCount: Int = 0,
    @SerializedName("checked_count") val checkedCount: Int = 0,
    @SerializedName("remaining_count") val remainingCount: Int = 0,
    @SerializedName("available_lists") val availableLists: List<String> = emptyList(),
    val aisles: List<AisleGroup> = emptyList(),
    val items: List<GroceryItem> = emptyList()
)

data class HealthPayload(
    val status: String = "unknown",
    @SerializedName("keep_mode") val keepMode: String = "demo_local",
    @SerializedName("keep_warning") val keepWarning: String? = null,
    @SerializedName("active_list_title") val activeListTitle: String = "Grocery List",
    @SerializedName("vision_mode") val visionMode: String = "demo_fallback"
)

data class ItemMutationPayload(
    val item: GroceryItem,
    @SerializedName("spoken_response") val spokenResponse: String,
    val list: GroceryListPayload
)

data class VisionScanPayload(
    @SerializedName("detected_product") val detectedProduct: String,
    @SerializedName("matched_item_id") val matchedItemId: String?,
    @SerializedName("matched_item_text") val matchedItemText: String?,
    val confidence: Float,
    @SerializedName("auto_checked") val autoChecked: Boolean,
    @SerializedName("vision_mode") val visionMode: String,
    @SerializedName("spoken_response") val spokenResponse: String,
    val list: GroceryListPayload
)
