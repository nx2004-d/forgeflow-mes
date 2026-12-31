package com.forgeflow.mes.order.coloring.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Default QR parser. Understands three shapes commonly used on production drawings:
 *   1. JSON object with keys such as orderNo/model/quantity/colorName/colorCode
 *   2. A URL with an orderNo (or order_no / workorderCode) query parameter
 *   3. A bare order number token
 *
 * <p>Only order identity is required; all other metadata is resolved from the work order
 * by the service. This is intentionally conservative: it never invents a quantity.
 */
@Component
@Order(100)
public class DefaultQrPayloadParser implements QrPayloadParser {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern QUERY = Pattern.compile("(?i)(?:^|[?&])(orderNo|order_no|workorderCode|workorder_no)=([^&#]+)");
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_\\-]{4,64}$");

    @Override
    public Parsed parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String value = raw.trim();

        Parsed json = fromJson(value);
        if (json != null) return json;

        Parsed fromUrl = fromQuery(value);
        if (fromUrl != null) return fromUrl;

        if (TOKEN.matcher(value).matches()) {
            Parsed parsed = new Parsed();
            parsed.orderNo = value;
            return parsed;
        }
        return null;
    }

    private Parsed fromJson(String value) {
        if (!(value.startsWith("{") && value.endsWith("}"))) return null;
        try {
            JsonNode node = JSON.readTree(value);
            if (node == null || !node.isObject()) return null;
            Parsed parsed = new Parsed();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String key = e.getKey();
                JsonNode n = e.getValue();
                String text = n.isValueNode() && !n.isNull() ? n.asText() : null;
                if (text == null || text.isEmpty()) continue;
                if (key.equalsIgnoreCase("orderNo") || key.equalsIgnoreCase("order_no")
                        || key.equalsIgnoreCase("workorderCode") || key.equalsIgnoreCase("workorder_code")
                        || key.equalsIgnoreCase("workorderNo")) parsed.orderNo = text;
                else if (key.equalsIgnoreCase("model") || key.equalsIgnoreCase("styleName")) parsed.model = text;
                else if (key.equalsIgnoreCase("colorName") || key.equalsIgnoreCase("color")) parsed.colorName = text;
                else if (key.equalsIgnoreCase("colorCode")) parsed.colorCode = text;
                else if (key.equalsIgnoreCase("remark") || key.equalsIgnoreCase("note")) parsed.remark = text;
                else if (key.equalsIgnoreCase("quantity") || key.equalsIgnoreCase("qty")
                        || key.equalsIgnoreCase("count")) {
                    try { parsed.quantity = Integer.valueOf(text); } catch (NumberFormatException ignored) { }
                }
            }
            return parsed.orderNo == null ? null : parsed;
        } catch (Exception ex) {
            return null;
        }
    }

    private Parsed fromQuery(String value) {
        Matcher matcher = QUERY.matcher(value);
        if (!matcher.find()) return null;
        try {
            Parsed parsed = new Parsed();
            parsed.orderNo = URLDecoder.decode(matcher.group(2), StandardCharsets.UTF_8.name());
            return parsed.orderNo.isEmpty() ? null : parsed;
        } catch (Exception ex) {
            return null;
        }
    }
}
