package com.mycompany.entapp.snowman;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class EnterpriseApplicationUTest {

    @Test
    public void legacyPortUsesDecimalEvenWithLeadingZeros() {
        assertEquals(10000, EnterpriseApplication.resolvePort(null, "010000"));
        assertEquals(8090, EnterpriseApplication.resolvePort(null, "invalid"));
    }

    @Test
    public void envPortTakesPriority() {
        assertEquals(8888, EnterpriseApplication.resolvePort("08888", "010000"));
    }
}
