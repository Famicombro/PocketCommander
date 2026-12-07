package com.famicombro.pocketcommander.input

import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.famicombro.pocketcommander.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InputExperienceTest {
    @Test
    fun processTraceSurvivesRecreationAndStaysBounded() {
        processInputTrace.clear()
        processInputTrace.enabled = true
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { processInputTrace.record(1) { "test marker" } }
                scenario.recreate()
                scenario.onActivity {
                    assertTrue(processInputTrace.snapshot().any { row -> row.contains("test marker") })
                }
            }
        } finally {
            processInputTrace.enabled = false
            processInputTrace.clear()
        }
        val tiny = InputTraceBuffer(2)
        tiny.enabled = true
        repeat(3) { tiny.record(it.toLong()) { "event $it" } }
        assertEquals(2, tiny.snapshot().size)
        assertTrue(tiny.snapshot().first().endsWith("event 1"))
    }

    @Test
    fun focusedEditorGetsUnownedKeyboardInput() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val field = EditText(activity)
                activity.setContentView(field)
                field.requestFocus()
                assertTrue(activity.window.currentFocus?.onCheckIsTextEditor() == true)
                assertFalse(shouldRouteKey(true, textFocused = true, owned = false))
            }
        }
    }
}
