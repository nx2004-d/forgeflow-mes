package com.forgeflow.mes.badge.controller;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.forgeflow.common.constant.HttpStatus;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.badge.domain.BadgePublicLink;
import com.forgeflow.mes.badge.domain.BadgePublicOrder;
import com.forgeflow.mes.badge.service.IBadgePublicService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Public customer progress endpoints for custom badge orders.
 */
@RestController
public class BadgePublicController
{
    @Autowired
    private IBadgePublicService badgePublicService;

    /**
     * Publish a customer progress link for a whole order.
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:query')")
    @PostMapping("/badge/admin/workorder/{workorderId}/publish")
    public AjaxResult publishOrder(@PathVariable("workorderId") Long workorderId,
                                   @RequestHeader(value = "Origin", required = false) String origin,
                                   @RequestHeader(value = "X-Badge-Api-Base", required = false) String apiPrefix,
                                   HttpServletRequest request)
    {
        BadgePublicLink link = badgePublicService.publishOrder(
                workorderId,
                resolveWebOrigin(origin, request),
                resolveApiBase(origin, apiPrefix, request),
                SecurityUtils.getUsername());
        if (link == null)
        {
            return AjaxResult.error(HttpStatus.NOT_FOUND, "订单不存在，无法发布客户进度链接");
        }
        return AjaxResult.success(link);
    }

    /**
     * Publish a customer progress link for a production flow card.
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:procard:query')")
    @PostMapping("/badge/admin/procard/{cardId}/publish")
    public AjaxResult publishCard(@PathVariable("cardId") Long cardId,
                                  @RequestHeader(value = "Origin", required = false) String origin,
                                  @RequestHeader(value = "X-Badge-Api-Base", required = false) String apiPrefix,
                                  HttpServletRequest request)
    {
        BadgePublicLink link = badgePublicService.publishCard(
                cardId,
                resolveWebOrigin(origin, request),
                resolveApiBase(origin, apiPrefix, request),
                SecurityUtils.getUsername());
        if (link == null)
        {
            return AjaxResult.error(HttpStatus.NOT_FOUND, "流转卡不存在，无法发布客户进度链接");
        }
        return AjaxResult.success(link);
    }

    /**
     * Customer-facing order progress by public token.
     */
    @GetMapping("/badge/public/orders/{token}")
    public AjaxResult getPublicOrder(@PathVariable("token") String token, HttpServletResponse response)
    {
        response.setHeader("Cache-Control", "no-store");
        BadgePublicOrder order = badgePublicService.selectPublicOrderByToken(token);
        if (order == null)
        {
            return AjaxResult.error(HttpStatus.NOT_FOUND, "订单进度链接不存在或已失效");
        }
        return AjaxResult.success(order);
    }

    /**
     * QR code for a public progress URL.
     */
    @GetMapping("/badge/public/qrcode")
    public void getQrCode(@RequestParam("target") String target,
                          HttpServletResponse response) throws Exception
    {
        if (StringUtils.isBlank(target))
        {
            response.setStatus(HttpStatus.BAD_REQUEST);
            return;
        }

        response.setContentType(MediaType.IMAGE_PNG_VALUE);
        response.setHeader("Cache-Control", "no-store");
        ImageIO.write(createQrImage(target), "PNG", response.getOutputStream());
    }

    /**
     * QR code for a public progress URL.
     */
    @GetMapping("/badge/public/qrcode/{token}")
    public void getPublicQrCode(@PathVariable("token") String token,
                                @RequestParam(value = "target", required = false) String target,
                                @RequestHeader(value = "Origin", required = false) String origin,
                                HttpServletRequest request,
                                HttpServletResponse response) throws Exception
    {
        BadgePublicOrder order = badgePublicService.selectPublicOrderByToken(token);
        if (order == null)
        {
            response.setStatus(HttpStatus.NOT_FOUND);
            return;
        }

        String qrContent = StringUtils.isNotBlank(target) ? target : resolveWebOrigin(origin, request) + "/public/track/" + token;
        response.setContentType(MediaType.IMAGE_PNG_VALUE);
        response.setHeader("Cache-Control", "no-store");
        ImageIO.write(createQrImage(qrContent), "PNG", response.getOutputStream());
    }

    private String resolveWebOrigin(String origin, HttpServletRequest request)
    {
        if (StringUtils.isNotBlank(origin))
        {
            return trimTrailingSlash(origin);
        }
        return request.getScheme() + "://" + request.getServerName() + ":" + request.getServerPort();
    }

    private String resolveApiBase(String origin, String apiPrefix, HttpServletRequest request)
    {
        String prefix = StringUtils.isBlank(apiPrefix) ? "" : apiPrefix;
        if (StringUtils.isNotBlank(origin))
        {
            return trimTrailingSlash(origin) + prefix;
        }
        return request.getScheme() + "://" + request.getServerName() + ":" + request.getServerPort();
    }

    private String trimTrailingSlash(String value)
    {
        while (value.endsWith("/"))
        {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private BufferedImage createQrImage(String content) throws Exception
    {
        Map<EncodeHintType, Object> hints = new HashMap<EncodeHintType, Object>();
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);

        BitMatrix bitMatrix = new MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, 260, 260, hints);
        BufferedImage image = new BufferedImage(bitMatrix.getWidth(), bitMatrix.getHeight(), BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < bitMatrix.getWidth(); x++)
        {
            for (int y = 0; y < bitMatrix.getHeight(); y++)
            {
                image.setRGB(x, y, bitMatrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF);
            }
        }
        return image;
    }
}
