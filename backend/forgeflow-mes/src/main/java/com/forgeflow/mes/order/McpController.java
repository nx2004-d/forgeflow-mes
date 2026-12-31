package com.forgeflow.mes.order;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import javax.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.forgeflow.mes.order.McpTools.map;

/** Stateless, single-message Streamable HTTP. Responses use JSON, not a server event stream. */
@RestController
public class McpController {
    private static final int MAX_BYTES=16384;
    private static final List<String> VERSIONS=Arrays.asList("2025-11-25","2025-06-18","2025-03-26");
    private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private final McpGrants grants;
    private final McpTools tools;

    public McpController(McpGrants grants,McpTools tools) {this.grants=grants;this.tools=tools;}

    @PostMapping("/mcp/mes")
    @PreAuthorize("hasAuthority('MES_MCP_READ')")
    public ResponseEntity<?> post(HttpServletRequest request,Authentication auth) {
        if(auth==null || !(auth.getDetails() instanceof McpGrants.Grant)) return ResponseEntity.status(401).build();
        McpGrants.Grant grant=(McpGrants.Grant)auth.getDetails();
        McpTools.Trace trace=new McpTools.Trace();
        ResponseEntity<?> reply;
        String outcome="OK";
        Object id=null;
        try {
            String version=request.getHeader("MCP-Protocol-Version");
            if(version!=null && !VERSIONS.contains(version)) throw new RpcError(400,-32600,"不支持的 MCP 协议版本");
            String type=Objects.toString(request.getContentType(),"").split(";",2)[0].trim();
            if(!"application/json".equalsIgnoreCase(type)) throw new RpcError(415,-32600,"需要 JSON 请求");
            Map<String,Object> message=decode(request.getInputStream());
            Object raw=message.get("id");
            if(raw instanceof Integer || raw instanceof Long || raw instanceof String &&
                ((String)raw).matches("[A-Za-z0-9._-]{1,96}")) id=raw;
            if(!"2.0".equals(message.get("jsonrpc")) || !(message.get("method") instanceof String) ||
                !only(message,"jsonrpc","method","params","id") || message.containsKey("id") && id==null)
                throw new RpcError(400,-32600,"无效请求");
            String method=(String)message.get("method");
            Map<String,Object> params=object(message.getOrDefault("params",Collections.emptyMap()));
            if("notifications/initialized".equals(method) || "notifications/cancelled".equals(method)) {
                if(id!=null) throw new RpcError(400,-32600,"通知不应带请求编号");
                trace.tool=method;
                reply=ResponseEntity.accepted().build();
            } else {
                if(id==null) throw new RpcError(400,-32600,"缺少请求编号");
                Map<String,Object> result=invoke(method,params,grant,trace);
                reply=ResponseEntity.ok(map("jsonrpc","2.0","id",id,"result",result));
            }
        } catch(RpcError error) {
            outcome="RPC_"+Math.abs(error.code);
            reply=error(error.status,id,error.code,error.getMessage());
        } catch(IOException malformed) {
            outcome="PARSE_ERROR";
            reply=error(400,id,-32700,"无法读取 JSON 请求");
        } catch(ServiceException denied) {
            boolean invalid=Integer.valueOf(400).equals(denied.getCode());
            outcome=invalid?"INVALID_INPUT":"DENIED";
            reply=error(200,id,invalid?-32602:-32001,invalid?"请核对查询参数":"无权执行此查询或记录不在授权范围内");
        } catch(RuntimeException unavailable) {
            outcome="UNAVAILABLE";
            reply=error(503,id,-32603,"查询暂不可用");
        }
        // Audit is intentionally outside the business read transaction. No audit, no returned data.
        try {grants.audit(grant.id,grant.user.getUserId(),trace.tool,outcome,trace.order,trace.day);}
        catch(RuntimeException noAudit) {return error(503,id,-32603,"查询暂不可用");}
        return reply;
    }

    private Map<String,Object> invoke(String method,Map<String,Object> params,McpGrants.Grant grant,McpTools.Trace trace) {
        switch(method) {
            case "initialize":
                trace.tool=method;
                if(!(params.get("protocolVersion") instanceof String) || !(params.get("capabilities") instanceof Map) ||
                    !(params.get("clientInfo") instanceof Map)) throw McpGrants.invalid();
                String requested=(String)params.get("protocolVersion");
                return map("protocolVersion",VERSIONS.contains(requested)?requested:VERSIONS.get(0),
                    "capabilities",map("tools",map("listChanged",false)),
                    "serverInfo",map("name","forgeflow-mes-read","version","1.0.0"));
            case "ping":
                trace.tool=method;
                return Collections.emptyMap();
            case "tools/list":
                trace.tool=method;
                if(!only(params,"_meta")) throw McpGrants.invalid();
                List<Map<String,Object>> allowed=new ArrayList<>();
                for(String name:grant.tools) allowed.add(descriptor(name));
                return map("tools",allowed);
            case "tools/call":
                trace.tool=method;
                if(!(params.get("name") instanceof String) || !only(params,"name","arguments","_meta"))
                    throw McpGrants.invalid();
                Map<String,Object> value=tools.call(grant,(String)params.get("name"),object(params.get("arguments")),trace);
                return map("content",Collections.singletonList(map("type","text","text",OrderFields.json(value))),
                    "structuredContent",value,"isError",false);
            default: throw new RpcError(200,-32601,"不支持此方法");
        }
    }

    static Map<String,Object> descriptor(String tool) {
        boolean day="daily_production".equals(tool);
        String key=day?"date":"serialNo";
        return map("name",tool,"description",McpTools.TOOLS.get(tool),
            "inputSchema",map("type","object","required",Collections.singletonList(key),"additionalProperties",false,
                "properties",map(key,map("type","string","pattern",day?"^[12][0-9]{3}-[0-9]{2}-[0-9]{2}$":"^[1-9][0-9]{0,18}$",
                    "description",day?"北京时间的日期，格式 YYYY-MM-DD":"完整生产流水号"))),
            "annotations",map("readOnlyHint",true,"destructiveHint",false,"idempotentHint",true,"openWorldHint",false));
    }

    private static boolean only(Map<String,Object> data,String... allowed) {
        return Arrays.asList(allowed).containsAll(data.keySet());
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object input) {
        if(!(input instanceof Map)) throw McpGrants.invalid();
        return (Map<String,Object>)input;
    }

    static Map<String,Object> decode(InputStream input) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] chunk=new byte[1024];
        for(int read;(read=input.read(chunk))!=-1;) {
            if(bytes.size()+read>MAX_BYTES) throw new RpcError(413,-32600,"请求过大");
            bytes.write(chunk,0,read);
        }
        byte[] raw=bytes.toByteArray();
        try(JsonParser parser=JSON.getFactory().createParser(raw)) {
            int depth=0,roots=0;
            JsonToken token;
            while((token=parser.nextToken())!=null) {
                if(depth==0 && (++roots>1 || token!=JsonToken.START_OBJECT)) throw new RpcError(400,-32600,"一次只允许一条请求");
                if(token.isStructStart() && ++depth>12) throw new RpcError(400,-32600,"请求层级过多");
                if(token.isStructEnd()) depth--;
                if(token.isNumeric() && parser.getTextLength()>20) throw McpGrants.invalid();
            }
        }
        return object(JSON.readValue(raw,Object.class));
    }

    private static ResponseEntity<?> error(int status,Object id,int code,String message) {
        return ResponseEntity.status(status).body(map("jsonrpc","2.0","id",id,"error",map("code",code,"message",message)));
    }

    static final class RpcError extends RuntimeException {
        final int status,code;
        RpcError(int status,int code,String message) {super(message);this.status=status;this.code=code;}
    }
}
