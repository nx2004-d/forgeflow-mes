package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Session-authenticated administrator actions. The MCP transport cannot invoke them. */
@RestController
@RequestMapping("/mes/mcp/grants")
@PreAuthorize("isAuthenticated() and !hasAuthority('MES_MCP_READ')")
public class McpGrantController {
    private final McpGrants service;
    public McpGrantController(McpGrants service) {this.service=service;}

    private ResponseEntity<AjaxResult> noStore(Object data) {
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(AjaxResult.success(data));
    }

    @GetMapping
    public ResponseEntity<AjaxResult> overview(@RequestParam(name="before",required=false) Long before,
                                               @RequestParam(name="activeOnly",defaultValue="false") boolean activeOnly) {
        return noStore(service.overview(before,activeOnly));
    }

    @PostMapping
    public ResponseEntity<AjaxResult> issue(@RequestBody Map<String,Object> body) {
        return noStore(service.issue(body));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<AjaxResult> revoke(@PathVariable long id) {
        service.revoke(id);
        return noStore(id);
    }
}
