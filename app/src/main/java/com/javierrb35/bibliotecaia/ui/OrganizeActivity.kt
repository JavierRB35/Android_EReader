package com.javierrb35.bibliotecaia.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.lifecycleScope
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.CategoryEntity
import com.javierrb35.bibliotecaia.data.CollectionEntity
import com.javierrb35.bibliotecaia.data.TagEntity
import kotlinx.coroutines.launch
import java.util.UUID
import com.google.android.material.tabs.TabLayout

/**
 * Organizador de la biblioteca (§7.3–7.4): categorías con subcategorías, etiquetas y
 * colecciones. Eliminar un elemento nunca elimina libros; solo sus relaciones.
 */
class OrganizeActivity : AppCompatActivity() {

    private val db by lazy { AppDatabase.get(this) }

    private lateinit var list: ListView
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var tabs: TabLayout
    private var categories = emptyList<CategoryEntity>()
    private var categoryIndex = OrganizationSearch(categories) { it.name }
    private var tagIndex = OrganizationSearch(emptyList<TagEntity>()) { it.name }
    private var collectionIndex = OrganizationSearch(emptyList<CollectionEntity>()) { it.name }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_organize)
        list = findViewById(R.id.organizationList)
        search = findViewById(R.id.organizationSearch)
        empty = findViewById(R.id.organizationEmpty)
        tabs = findViewById(R.id.organizationTabs)
        list.emptyView = empty
        tabs.addTab(tabs.newTab().setText(R.string.organize_section_categories))
        tabs.addTab(tabs.newTab().setText(R.string.organize_section_tags))
        tabs.addTab(tabs.newTab().setText(R.string.organize_section_collections))
        tabs.selectTab(tabs.getTabAt(savedInstanceState?.getInt("organization_tab") ?: 0))
        search.setText(savedInstanceState?.getString("organization_query").orEmpty())
        findViewById<View>(R.id.organizationAdd).setOnClickListener {
            when (tabs.selectedTabPosition) {
                0 -> promptNewCategory()
                1 -> promptNewTag()
                else -> promptNewCollection()
            }
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                search.text.clear()
                render()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        search.doOnTextChanged { _, _, _, _ -> render() }
        render()
        observeAll()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("organization_tab", tabs.selectedTabPosition)
        outState.putString("organization_query", search.text.toString())
        super.onSaveInstanceState(outState)
    }

    private fun observeAll() {
        lifecycleScope.launch {
            db.categoryDao().observeAll().collect {
                categories = it
                categoryIndex = OrganizationSearch(it) { item -> item.name }
                if (tabs.selectedTabPosition == 0) render()
            }
        }
        lifecycleScope.launch {
            db.tagDao().observeAll().collect {
                tagIndex = OrganizationSearch(it) { item -> item.name }
                if (tabs.selectedTabPosition == 1) render()
            }
        }
        lifecycleScope.launch {
            db.collectionDao().observeAll().collect {
                collectionIndex = OrganizationSearch(it) { item -> item.name }
                if (tabs.selectedTabPosition == 2) render()
            }
        }
    }

    private fun render() {
        val query = search.text.toString()
        empty.setText(if (query.isBlank()) R.string.organize_empty else R.string.organization_no_matches)
        when (tabs.selectedTabPosition) {
            0 -> {
                search.setHint(R.string.organization_search_categories)
                val visible = categoryIndex.matching(query)
                val parents = categories.associateBy { it.id }
                rows(visible.map { category ->
                    category.parentId?.let { parents[it] }?.let { parent ->
                        getString(R.string.organization_subcategory, category.name, parent.name)
                    } ?: category.name
                }) { position -> showCategoryOptions(visible[position], categories) }
            }
            1 -> {
                search.setHint(R.string.organization_search_tags)
                val visible = tagIndex.matching(query)
                rows(visible.map { it.name }) { position -> showTagOptions(visible[position]) }
            }
            else -> {
                search.setHint(R.string.organization_search_collections)
                val visible = collectionIndex.matching(query)
                rows(visible.map { it.name }) { position -> showCollectionOptions(visible[position]) }
            }
        }
    }

    private fun rows(labels: List<String>, onClick: (Int) -> Unit) {
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        list.setOnItemClickListener { _, _, position, _ -> onClick(position) }
    }

    // ---------- Categorías ----------

    private fun showCategoryOptions(category: CategoryEntity, all: List<CategoryEntity>) {
        val options = arrayOf(
            getString(R.string.organize_rename),
            getString(R.string.organize_convert_to_subcategory),
            getString(R.string.organize_delete)
        )
        AlertDialog.Builder(this)
            .setTitle(category.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> promptRename(category.name) { newName ->
                        lifecycleScope.launch {
                            db.categoryDao().update(category.copy(name = newName))
                        }
                    }
                    1 -> promptCategoryParent(category, all)
                    2 -> confirmDelete(category.name) {
                        lifecycleScope.launch {
                            db.categoryDao().deleteRefsForCategory(category.id)
                            db.categoryDao().deleteById(category.id)
                            // Las subcategorías pasan a raíz para no perderlas
                            all.filter { it.parentId == category.id }.forEach { child ->
                                db.categoryDao().update(child.copy(parentId = null))
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun promptNewCategory() {
        val input = EditText(this).apply { hint = getString(R.string.organize_category_name) }
        AlertDialog.Builder(this)
            .setTitle(R.string.organize_new_category)
            .setView(input)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch {
                        val count = db.categoryDao().allOnce().size
                        db.categoryDao().insert(
                            CategoryEntity(
                                id = UUID.randomUUID().toString(),
                                name = name,
                                parentId = null,
                                sortOrder = count
                            )
                        )
                    }
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun promptCategoryParent(category: CategoryEntity, all: List<CategoryEntity>) {
        val others = all.filter { it.id != category.id && it.parentId == null }
        val choices = listOf("" to getString(R.string.organize_no_parent)) +
            others.map { it.id to it.name }
        SearchableOrganizationChoice.show(this, getString(R.string.organize_convert_to_subcategory),
            choices, category.parentId.orEmpty()) { chosen ->
            lifecycleScope.launch {
                db.categoryDao().update(category.copy(parentId = chosen.ifEmpty { null }))
            }
        }
    }

    // ---------- Etiquetas ----------

    private fun showTagOptions(tag: TagEntity) {
        val options = arrayOf(getString(R.string.organize_rename), getString(R.string.organize_delete))
        AlertDialog.Builder(this)
            .setTitle(tag.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> promptRename(tag.name) { newName ->
                        lifecycleScope.launch { db.tagDao().update(tag.copy(name = newName)) }
                    }
                    1 -> confirmDelete(tag.name) {
                        lifecycleScope.launch {
                            db.tagDao().deleteRefsForTag(tag.id)
                            db.tagDao().deleteById(tag.id)
                        }
                    }
                }
            }
            .show()
    }

    private fun promptNewTag() {
        val input = EditText(this).apply { hint = getString(R.string.organize_tag_name) }
        AlertDialog.Builder(this)
            .setTitle(R.string.organize_new_tag)
            .setView(input)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch {
                        db.tagDao().insert(TagEntity(id = UUID.randomUUID().toString(), name = name))
                    }
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    // ---------- Colecciones ----------

    private fun showCollectionOptions(collection: CollectionEntity) {
        val options = arrayOf(
            getString(R.string.organize_open),
            getString(R.string.organize_rename),
            getString(R.string.organize_delete)
        )
        AlertDialog.Builder(this)
            .setTitle(collection.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startActivity(
                        Intent(this, MainActivity::class.java)
                            .putExtra("collection_id", collection.id)
                            .putExtra("collection_name", collection.name)
                    )
                    1 -> promptRename(collection.name) { newName ->
                        lifecycleScope.launch { db.collectionDao().update(collection.copy(name = newName)) }
                    }
                    2 -> confirmDelete(collection.name) {
                        lifecycleScope.launch {
                            db.collectionDao().deleteRefsForCollection(collection.id)
                            db.collectionDao().deleteById(collection.id)
                        }
                    }
                }
            }
            .show()
    }

    private fun promptNewCollection() {
        val input = EditText(this).apply { hint = getString(R.string.organize_collection_name) }
        AlertDialog.Builder(this)
            .setTitle(R.string.organize_new_collection)
            .setView(input)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch {
                        db.collectionDao().insert(
                            CollectionEntity(
                                id = UUID.randomUUID().toString(),
                                name = name,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    // ---------- Utilidades de diálogos y filas ----------

    private fun promptRename(current: String, onRename: (String) -> Unit) {
        val input = EditText(this).apply { setText(current) }
        AlertDialog.Builder(this)
            .setTitle(R.string.organize_rename)
            .setView(input)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty() && name != current) onRename(name)
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun confirmDelete(name: String, onDelete: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.organize_delete_confirm, name))
            .setPositiveButton(R.string.organize_delete) { _, _ -> onDelete() }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }
}
