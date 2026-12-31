package com.forgeflow.mes.order.coloring.v2;

import java.util.Map;

/**
 * Pluggable parser for factory drawing QR codes.
 *
 * <p>The real drawing QR sample is not available yet. The default implementation only
 * extracts an order number (or a URL carrying one) and lets the service resolve model,
 * quantity and other fields from the database. When a real sample arrives, provide a new
 * bean implementing this interface and mark it {@code @Primary}; no service changes needed.
 */
public interface QrPayloadParser {

    /** Parsed fields. Unknown keys are ignored by the service. */
    class Parsed {
        public String orderNo;
        public String model;
        public Integer quantity;
        public String colorName;
        public String colorCode;
        public String remark;
    }

    /** Return null when this parser cannot understand the payload. */
    Parsed parse(String raw);
}
