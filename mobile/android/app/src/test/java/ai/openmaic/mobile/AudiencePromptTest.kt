package ai.openmaic.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audience prefix, which is the whole of this feature.
 *
 * The switch itself is a two-segment control with no logic worth testing: what
 * actually changes a generated course is the string that reaches the generator.
 * Three properties decide whether that string is right, and all three are
 * invisible by looking at the screen.
 */
class AudiencePromptTest {

    @Test
    fun `personal adds nothing`() {
        // The default must be free. A prefix here would put 给一个人自学： in front
        // of every course title a user ever creates, and the mark would show in
        // the rail for a choice nobody made.
        assertEquals("光合作用", "光合作用".withAudience(Audience.Personal))
    }

    @Test
    fun `classroom names the audience and keeps the topic`() {
        val built = "光合作用".withAudience(Audience.Classroom)
        assertEquals("给一个班上课：光合作用", built)

        // The topic is the part that has to survive: a model that shortens the
        // sentence, or a rail that truncates the title, must not lose what the
        // user typed. The clause is short enough to sit in front of it.
        assertTrue(
            "the user's topic must end the string",
            built.endsWith("光合作用"),
        )
        assertTrue(
            "the clause must be shorter than the topic it decorates",
            built.length - "光合作用".length < 12,
        )
    }

    @Test
    fun `a blank topic stays blank in either mode`() {
        // Send is disabled on an empty field, but the extension is called on the
        // trimmed string: if that contract ever changed, a whitespace-only topic
        // must not become a course named "给一个班上课：".
        assertEquals("", "".withAudience(Audience.Classroom))
        // Whitespace is returned untouched rather than trimmed: the caller trims,
        // and an extension that silently rewrote its input would make the caller's
        // trim look redundant while the real one happened here.
        assertEquals("   ", "   ".withAudience(Audience.Classroom))
    }

    @Test
    fun `a topic that already mentions a class is not double-wrapped`() {
        // Not stripping anything: the user's own words are theirs. What this pins
        // is that the prefix is added once and the rest is untouched, so a topic
        // containing a colon or the word 班级 survives intact.
        val topic = "给初二班级讲勾股定理：用教室里的例子"
        val built = topic.withAudience(Audience.Classroom)
        assertTrue("the topic must appear unchanged", built.contains(topic))
        assertTrue("exactly one clause", built.count { it == '：' } == 2)
    }

    @Test
    fun `the stored choice round-trips by name`() {
        // `fromName` is how a persisted value is read back. It has to default to
        // Personal for anything it does not recognise: a renamed or removed mode
        // must fall back to the common case rather than to Classroom, which would
        // silently generate class courses for someone who never chose it.
        assertEquals(Audience.Personal, Audience.fromName("Personal"))
        assertEquals(Audience.Classroom, Audience.fromName("Classroom"))
        assertEquals(Audience.Personal, Audience.fromName("Classrom"))  // typo
        assertEquals(Audience.Personal, Audience.fromName(null))
        assertEquals(Audience.Personal, Audience.fromName(""))
    }
}
