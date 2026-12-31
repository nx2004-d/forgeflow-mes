package com.forgeflow.mes.badge.controller;

import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.badge.service.IBadgeOrderProgressService;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin order progress board for custom badge production.
 */
@RestController
@RequestMapping("/badge/admin/progress")
public class BadgeOrderProgressController extends BaseController
{
    @Autowired
    private IBadgeOrderProgressService badgeOrderProgressService;

    @GetMapping("/board")
    @PreAuthorize("@ss.hasPermi('badge:progress:board')")
    public AjaxResult board(ProWorkorder query)
    {
        startPage();
        BadgeOrderProgressBoard board = badgeOrderProgressService.selectBoard(query);
        return AjaxResult.success(board);
    }
}
