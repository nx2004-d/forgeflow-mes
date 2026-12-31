package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/mes/order-dict")
public class OrderDictController {
    private final OrderDictService service;

    public OrderDictController(OrderDictService service) {
        this.service = service;
    }

    @GetMapping("/options")
    @PreAuthorize("isAuthenticated()")
    public AjaxResult options() {
        return AjaxResult.success(service.options());
    }

    @GetMapping("/categories")
    @PreAuthorize("@ss.hasPermi('mes:order-dict:list')")
    public AjaxResult categories() {
        return AjaxResult.success(service.categories());
    }

    @GetMapping("/items")
    @PreAuthorize("@ss.hasPermi('mes:order-dict:list')")
    public AjaxResult items(@RequestParam Map<String, String> query) {
        return AjaxResult.success(service.items(query));
    }

    @PostMapping("/items")
    @PreAuthorize("@ss.hasPermi('mes:order-dict:add')")
    public AjaxResult create(@RequestBody Map<String, Object> body) {
        return AjaxResult.success(service.create(body));
    }

    @PutMapping("/items/{id}")
    @PreAuthorize("@ss.hasPermi('mes:order-dict:edit')")
    public AjaxResult update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return AjaxResult.success(service.update(id, body));
    }

    @PatchMapping("/items/{id}/status")
    @PreAuthorize("@ss.hasPermi('mes:order-dict:edit')")
    public AjaxResult status(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return AjaxResult.success(service.updateStatus(id, body));
    }

    @PostMapping("/items/{id}/merge")
    @PreAuthorize("@ss.hasPermi('mes:order-dict:edit')")
    public AjaxResult merge(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return AjaxResult.success(service.merge(id, body));
    }
}
