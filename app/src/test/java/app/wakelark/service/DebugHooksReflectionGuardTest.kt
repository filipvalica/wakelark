package app.wakelark.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The emulator build's DebugHooks reads VoiceService fields and calls its methods by name, through
 * reflection, so a move that compiles can still break the smoke run (2026-12-02: isVoiceActive moved
 * into Conversation and every status poll failed). Each name it uses must resolve on the compiled
 * classes: a field on VoiceService or its Conversation holder, a method on VoiceService.
 */
class DebugHooksReflectionGuardTest {
    private val hooks = listOf("src/emulator/java/app/wakelark/debug/DebugHooks.kt", "app/src/emulator/java/app/wakelark/debug/DebugHooks.kt")
        .map(::File).first { it.exists() }.readText()

    @Test
    fun everyFieldReadByNameExists() {
        val names = Regex("""field\(svc, "(\w+)"\)""").findAll(hooks).map { it.groupValues[1] }.toList()
        assertTrue("DebugHooks reads no fields: the pattern no longer matches", names.isNotEmpty())
        val fields = (VoiceService::class.java.declaredFields + Conversation::class.java.declaredFields).map { it.name }.toSet()
        val missing = names.filterNot { it in fields }
        assertTrue("DebugHooks reads fields that are on neither VoiceService nor Conversation: $missing", missing.isEmpty())
    }

    @Test
    fun everyMethodCalledByNameExists() {
        val names = Regex("""invoke\(svc, "(\w+)"""").findAll(hooks).map { it.groupValues[1] }.toList()
        assertTrue("DebugHooks calls no methods: the pattern no longer matches", names.isNotEmpty())
        val methods = VoiceService::class.java.declaredMethods.map { it.name }.toSet()
        val missing = names.filterNot { it in methods }
        assertTrue("DebugHooks calls methods VoiceService no longer declares: $missing", missing.isEmpty())
    }
}
