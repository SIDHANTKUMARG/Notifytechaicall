package com.notifytechai.callsync

/** Pure policy predicate: exact composite identity, never a substring, default SIM, or number inference. */
object SharingRules {
    fun allows(id: String?, component: String?, selected: Set<Pair<String, String>>): Boolean =
        !id.isNullOrBlank() && !component.isNullOrBlank() && selected.contains(id to component)
}
