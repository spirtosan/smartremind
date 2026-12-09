package com.smartremind.agent

import android.content.Context
import java.io.File

/**
 * The reminder assistant's plain-file layer (the "lens", doc 02 §1 Layer 2). The **brain** ships
 * read-only in assets (the `app_base` assets); the **profile** and learned **rules** are the
 * user's, written in their private files dir and edited only by chatting.
 *
 * [BrainSource] is the pure contract [AgentPrompt] depends on, so the prompt is unit-testable
 * without Android. [ProfileStore] is the read/write contract the memory tools (M-E flywheel) depend
 * on. [BrainFiles] is the real, Context-backed implementation of both.
 */
interface BrainSource {
    /** A shipped brain file by name, e.g. "INDEX.md" or "brain.md". Empty string if missing. */
    fun brain(name: String): String

    /** The user's plain-language profile (`profile.md`), or empty if not created yet. */
    fun profile(): String

    /** The learned standing rules (`rules.jsonl`), or empty if none yet. */
    fun rules(): String
}

/**
 * The user-owned files the flywheel writes: standing rules (`rules.jsonl`) and preferences
 * (`profile.md`). Split from [BrainSource] so the memory tools can be unit-tested against a fake
 * without pulling in the read-only brain assets.
 */
interface ProfileStore {
    fun readRules(): String
    fun writeRules(content: String)
    fun readProfile(): String
    fun writeProfile(content: String)
}

class BrainFiles(private val context: Context) : BrainSource, ProfileStore {

    private val userDir: File by lazy { File(context.filesDir, USER_DIR).apply { mkdirs() } }

    override fun brain(name: String): String =
        runCatching {
            context.assets.open("$ASSET_DIR/$name").bufferedReader().use { it.readText() }
        }.getOrDefault("")

    override fun profile(): String = readUser(PROFILE_FILE)

    override fun rules(): String = readUser(RULES_FILE)

    // ProfileStore (the flywheel's read/write surface).
    override fun readProfile(): String = readUser(PROFILE_FILE)
    override fun writeProfile(content: String) = writeUser(PROFILE_FILE, content)
    override fun readRules(): String = readUser(RULES_FILE)
    override fun writeRules(content: String) = writeUser(RULES_FILE, content)

    /** Overwrite a user file (profile/rules). Used by the agent's write tools from M-C on. */
    fun writeUser(name: String, content: String) {
        runCatching { File(userDir, name).writeText(content) }
    }

    private fun readUser(name: String): String =
        runCatching { File(userDir, name).takeIf { it.exists() }?.readText().orEmpty() }.getOrDefault("")

    companion object {
        const val ASSET_DIR = "app_base"
        const val USER_DIR = "smartremind"
        const val PROFILE_FILE = "profile.md"
        const val RULES_FILE = "rules.jsonl"
    }
}
