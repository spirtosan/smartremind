package com.smartremind.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * D-42: no instrumentation (Room's MigrationTestHelper) is available in this environment, so this
 * asserts the migration's additive character against Room's own exported schema JSON instead (per
 * CLAUDE.md "Room migration required" — both phones carry live data, destructive is unacceptable).
 * Real on-device verification of MIGRATION_2_3 against each phone's live v2 database is a manual
 * checklist item (Session 10 proposal), not something a JVM test can exercise.
 */
class SchemaMigrationTest {

    private fun schema(version: Int): kotlinx.serialization.json.JsonObject {
        val file = File("schemas/com.smartremind.data.AppDatabase/$version.json")
        check(file.exists()) { "Expected Room-exported schema at ${file.absolutePath} — run a build first (room { schemaDirectory(...) })." }
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun entityFields(schema: kotlinx.serialization.json.JsonObject, tableName: String) =
        schema["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == tableName }["fields"]!!.jsonArray
            .map { it.jsonObject }

    @Test
    fun `v3 bumps the version and adds exactly one additive, defaulted column to tasks`() {
        val v2 = schema(2)
        val v3 = schema(3)

        assertEquals(2, v2["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
        assertEquals(3, v3["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)

        val v2TaskColumns = entityFields(v2, "tasks").map { it["columnName"]!!.jsonPrimitive.content }.toSet()
        val v3TaskFields = entityFields(v3, "tasks")
        val v3TaskColumns = v3TaskFields.map { it["columnName"]!!.jsonPrimitive.content }.toSet()

        // Additive: every v2 column is still present, plus exactly one new one.
        assertTrue("v2 tasks columns must all survive into v3", v2TaskColumns.all { it in v3TaskColumns })
        assertEquals(setOf("alarm_mode"), v3TaskColumns - v2TaskColumns)

        val alarmMode = v3TaskFields.first { it["columnName"]!!.jsonPrimitive.content == "alarm_mode" }
        assertEquals("INTEGER", alarmMode["affinity"]!!.jsonPrimitive.content)
        assertEquals(true, alarmMode["notNull"]!!.jsonPrimitive.boolean)
        assertEquals("0", alarmMode["defaultValue"]!!.jsonPrimitive.content)
    }

    @Test
    fun `v3 leaves every other table's columns untouched`() {
        val v2 = schema(2)
        val v3 = schema(3)
        val otherTables = listOf("reminder_rules", "tags", "task_tags", "completion_log", "meter_readings")

        for (table in otherTables) {
            val v2Columns = entityFields(v2, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet()
            val v3Columns = entityFields(v3, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet()
            assertEquals("table '$table' must be unchanged between v2 and v3", v2Columns, v3Columns)
        }
    }

    // --- Lists feature (doc 03): v4 = two brand-new tables, nothing existing touched ---

    private fun tableNames(schema: kotlinx.serialization.json.JsonObject) =
        schema["database"]!!.jsonObject["entities"]!!.jsonArray.map { it.jsonObject["tableName"]!!.jsonPrimitive.content }.toSet()

    @Test
    fun `v4 only adds the two list tables`() {
        val v3 = schema(3)
        val v4 = schema(4)
        assertEquals(4, v4["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
        assertEquals(setOf("checklists", "checklist_items"), tableNames(v4) - tableNames(v3))
        for (table in tableNames(v3)) {
            val before = entityFields(v3, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet()
            val after = entityFields(v4, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet()
            assertEquals("table '$table' must be unchanged between v3 and v4", before, after)
        }
    }

    @Test
    fun `MIGRATION_3_4 creates exactly the columns Room expects`() {
        val v4 = schema(4)
        val expected = mapOf(
            "checklists" to setOf("id", "title", "task_id", "created_at", "updated_at", "deleted_at"),
            "checklist_items" to setOf("id", "list_id", "text", "done", "done_at", "sort_order", "created_at", "updated_at", "deleted_at"),
        )
        for ((table, columns) in expected) {
            assertEquals(columns, entityFields(v4, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet())
        }
        // The migration's CREATE statements must match Room's own (compared in the schema JSON's createSql).
        val createSql = schema(4)["database"]!!.jsonObject["entities"]!!.jsonArray.map { it.jsonObject }
            .filter { it["tableName"]!!.jsonPrimitive.content in expected.keys }
            .associate { it["tableName"]!!.jsonPrimitive.content to it["createSql"]!!.jsonPrimitive.content }
        assertEquals(
            "CREATE TABLE IF NOT EXISTS `\${TABLE_NAME}` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `task_id` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`))",
            createSql["checklists"],
        )
        assertEquals(
            "CREATE TABLE IF NOT EXISTS `\${TABLE_NAME}` (`id` TEXT NOT NULL, `list_id` TEXT NOT NULL, `text` TEXT NOT NULL, `done` INTEGER NOT NULL, `done_at` INTEGER, `sort_order` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`))",
            createSql["checklist_items"],
        )
    }

    // --- Skip dates (2026-10-07): v5 = one nullable TEXT column on tasks, nothing else touched ---

    @Test
    fun `v5 adds only the nullable skip_dates column to tasks`() {
        val v4 = schema(4)
        val v5 = schema(5)
        assertEquals(5, v5["database"]!!.jsonObject["version"]!!.jsonPrimitive.int)
        assertEquals(tableNames(v4), tableNames(v5))
        val before = entityFields(v4, "tasks").map { it["columnName"]!!.jsonPrimitive.content }.toSet()
        val afterFields = entityFields(v5, "tasks")
        assertEquals(setOf("skip_dates"), afterFields.map { it["columnName"]!!.jsonPrimitive.content }.toSet() - before)
        val col = afterFields.first { it["columnName"]!!.jsonPrimitive.content == "skip_dates" }
        assertEquals("TEXT", col["affinity"]!!.jsonPrimitive.content)
        assertTrue("skip_dates must be nullable (MIGRATION_4_5 adds it without a default)", col["notNull"]?.jsonPrimitive?.boolean != true)
        for (table in tableNames(v4) - "tasks") {
            assertEquals(
                "table '$table' must be unchanged between v4 and v5",
                entityFields(v4, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet(),
                entityFields(v5, table).map { it["columnName"]!!.jsonPrimitive.content }.toSet(),
            )
        }
    }
}
