package com.notifytechai.callsync
import org.junit.Assert.*
import org.junit.Test
class SharingRulesTest {
    private val allowed = setOf("work-123" to "phone/Service")
    @Test fun selectedAccountPasses() { assertTrue(SharingRules.allows("work-123","phone/Service",allowed)) }
    @Test fun personalAccountFails() { assertFalse(SharingRules.allows("personal","phone/Service",allowed)) }
    @Test fun unknownIdentityFails() {
        assertFalse(SharingRules.allows(null,"phone/Service",allowed))
        assertFalse(SharingRules.allows("work-123",null,allowed))
        assertFalse(SharingRules.allows("","",allowed))
    }
    @Test fun sameIdDifferentProviderFails() { assertFalse(SharingRules.allows("work-123","voip/Service",allowed)) }
    @Test fun substringIsNotMatch() { assertFalse(SharingRules.allows("123","phone/Service",allowed)) }
    @Test fun noSelectionSharesNothing() { assertFalse(SharingRules.allows("work-123","phone/Service",emptySet())) }
}
