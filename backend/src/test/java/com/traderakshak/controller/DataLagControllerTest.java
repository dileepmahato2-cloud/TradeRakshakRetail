package com.traderakshak.controller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DataLagControllerTest {

    @Test
    void csvCellsAreQuotedAndFormulasNeutralised() {
        assertEquals("", DataLagController.cell(null));
        assertEquals("dashboard", DataLagController.cell("dashboard"));
        assertEquals("\"a,b\"", DataLagController.cell("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", DataLagController.cell("say \"hi\""));
        assertEquals("'=HYPERLINK(1)", DataLagController.cell("=HYPERLINK(1)"));
        assertEquals("30", DataLagController.cell(30));
    }
}
