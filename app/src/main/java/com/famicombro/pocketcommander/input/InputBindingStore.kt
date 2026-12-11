package com.famicombro.pocketcommander.input

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class InputBindingStore(context: Context) {
    private val prefs = context.getSharedPreferences("controller_bindings", Context.MODE_PRIVATE)

    fun load(): InputLayout = try {
        decode(prefs.getString("layout", null))
    } catch (_: ClassCastException) {
        InputLayout()
    }

    fun save(layout: InputLayout) {
        prefs.edit { putString("layout", encode(layout)) }
    }

    fun saveConfirmed(layout: InputLayout): Boolean {
        val previous = prefs.getString("layout", null)
        if (prefs.edit().putString("layout", encode(layout)).commit()) return true
        // A failed commit may still have updated the in-process preference value.
        prefs.edit { putString("layout", previous) }
        return false
    }

    companion object {
        fun encode(layout: InputLayout): String {
            val profiles = JSONArray()
            layout.profileIds().forEach { profile ->
                val actions = JSONObject()
                layout.overrides(profile).forEach { (action, binding) ->
                    val value = binding?.let {
                        JSONObject().put("source", it.source).put("key", it.key).put("scan", it.scan)
                            .put("axis", it.axis).put("direction", it.direction)
                    }
                    actions.put(action.name, value ?: JSONObject.NULL)
                }
                val hotkeys = JSONObject()
                encodeHotkeys(layout.hotkeyOverrides(profile)).forEach { (key, action) ->
                    hotkeys.put(key, action ?: JSONObject.NULL)
                }
                profiles.put(
                    JSONObject().put("descriptor", profile.descriptor).put("vendor", profile.vendor)
                        .put("product", profile.product).put("actions", actions).put("hotkeys", hotkeys)
                )
            }
            return JSONObject().put("version", 3).put("profiles", profiles).toString()
        }

        fun decode(json: String?): InputLayout {
            if (json == null) return InputLayout()
            return try {
                val root = JSONObject(json)
                val version = root.getInt("version")
                require(version in 1..3)
                val entries = root.getJSONArray("profiles")
                val hotkeys = mutableMapOf<ControllerProfile, Map<Hotkey, HotkeyAction?>>()
                val profiles = buildMap {
                    for (i in 0 until entries.length()) {
                        val data = entries.getJSONObject(i)
                        val profile = ControllerProfile(
                            data.getString("descriptor"), data.getInt("vendor"), data.getInt("product")
                        )
                        require(profile.descriptor.isNotBlank())
                        val actions = data.getJSONObject("actions")
                        val decoded = buildMap {
                            for (name in actions.keys()) {
                                val action = InputAction.valueOf(name)
                                put(action, if (actions.isNull(name)) null else readBinding(actions.getJSONObject(name)))
                            }
                        }
                        val assigned = decoded.values.filterNotNull()
                        require(assigned.indices.none { index ->
                            assigned.take(index).any {
                                it.matchesAssignment(assigned[index]) || assigned[index].matchesAssignment(it)
                            }
                        })
                        require(profile !in this)
                        put(profile, if (version == 1) migrateLegacyStart(decoded) else decoded)
                        val chords = data.optJSONObject("hotkeys")
                        if (chords != null) {
                            val stored = decodeHotkeys(chords.keys().asSequence().associateWith { key ->
                                if (chords.isNull(key)) null else chords.optString(key)
                            })
                            hotkeys[profile] = migrateFactoryHotkeys(version, stored)
                        }
                    }
                }
                InputLayout(profiles, hotkeys)
            } catch (_: JSONException) {
                InputLayout()
            } catch (_: IllegalArgumentException) {
                InputLayout()
            }
        }

        private fun readBinding(item: JSONObject): InputBinding {
            val binding = InputBinding(
                item.getInt("source"), item.getInt("key"), item.getInt("scan"),
                item.getInt("axis"), item.getInt("direction")
            )
            require(
                binding.axis == -1 && binding.direction == 0 && isBindableKey(binding.key) ||
                    binding.axis in supportedAxes && binding.key == 0 && binding.direction in setOf(-1, 1)
            )
            return binding
        }
    }
}

internal val supportedAxes = setOf(
    android.view.MotionEvent.AXIS_LTRIGGER, android.view.MotionEvent.AXIS_RTRIGGER,
    android.view.MotionEvent.AXIS_HAT_X, android.view.MotionEvent.AXIS_HAT_Y,
    android.view.MotionEvent.AXIS_X, android.view.MotionEvent.AXIS_Y,
    android.view.MotionEvent.AXIS_Z, android.view.MotionEvent.AXIS_RZ
)
