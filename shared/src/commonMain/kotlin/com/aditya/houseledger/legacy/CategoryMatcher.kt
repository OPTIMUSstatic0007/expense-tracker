package com.aditya.houseledger.legacy

import com.aditya.houseledger.data.entities.CategoryEntity

const val DEFAULT_NEW_CATEGORY_EMOJI = "\uD83C\uDFF7\uFE0F"

/** Case-insensitive, trimmed lookup of categories by name. [add] registers categories created mid-import. */
class CategoryMatcher(categories: List<CategoryEntity>) {
    private val byName = LinkedHashMap<String, CategoryEntity>()

    init { categories.forEach(::add) }

    fun add(category: CategoryEntity) { byName.putIfAbsent(key(category.name), category) }

    fun find(name: String): CategoryEntity? = byName[key(name)]

    private fun key(name: String) = name.trim().lowercase()
}
