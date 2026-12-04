package com.lxstats

import org.junit.Assert.*
import org.junit.Test

class ServiceListTest {
    private val service = "com.lxstats/.StatsListenerService"
    @Test fun fullAndShortNamesMatchExactly() {
        assertTrue(ServiceList.contains("com.lxstats/com.lxstats.StatsListenerService", service))
        assertFalse(ServiceList.contains("com.lxstats/.StatsListenerServiceFake", service))
        assertFalse(ServiceList.contains("com.other/.StatsListenerService", service))
    }
    @Test fun addPreservesOtherAppsAndSamePackageServices() {
        val original = "com.other/.Listener:com.lxstats/.OtherService"
        assertEquals("$original:$service", ServiceList.add(original, service))
    }
    @Test fun existingEntryIsNotDuplicated() {
        val full = "com.lxstats/com.lxstats.StatsListenerService"
        assertEquals(full, ServiceList.add(full, service))
    }
    @Test fun emptyAndNullSentinelsAreHandled() {
        assertEquals(service, ServiceList.add("null", service))
        assertEquals(service, ServiceList.add(" : ", service))
        assertFalse(ServiceList.contains("null", service))
    }
}
