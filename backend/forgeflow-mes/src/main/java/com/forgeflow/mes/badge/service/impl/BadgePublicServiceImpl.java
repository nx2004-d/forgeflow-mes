package com.forgeflow.mes.badge.service.impl;

import com.forgeflow.common.utils.DateUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.badge.domain.BadgePublicLink;
import com.forgeflow.mes.badge.domain.BadgePublicOrder;
import com.forgeflow.mes.badge.domain.BadgePublicToken;
import com.forgeflow.mes.badge.mapper.BadgePublicTokenMapper;
import com.forgeflow.mes.badge.service.IBadgeOrderProgressService;
import com.forgeflow.mes.badge.service.IBadgePublicService;
import com.forgeflow.mes.pro.domain.ProCard;
import com.forgeflow.mes.pro.domain.ProCardProcess;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.mapper.ProCardMapper;
import com.forgeflow.mes.pro.mapper.ProCardProcessMapper;
import com.forgeflow.mes.pro.mapper.ProWorkorderMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * Builds a sanitized progress payload from existing FORGEFLOW MES workorder data.
 */
@Service
public class BadgePublicServiceImpl implements IBadgePublicService
{
    @Autowired
    private com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper orderFlowMapper;

    @Autowired
    private BadgePublicTokenMapper badgePublicTokenMapper;

    @Autowired
    private IBadgeOrderProgressService badgeOrderProgressService;

    @Autowired
    private ProWorkorderMapper proWorkorderMapper;

    @Autowired
    private ProCardMapper proCardMapper;

    @Autowired
    private ProCardProcessMapper proCardProcessMapper;

    @Override
    public BadgePublicOrder selectPublicOrderByToken(String token)
    {
        BadgePublicToken publicToken = badgePublicTokenMapper.selectActiveTokenByToken(token);
        if (publicToken == null || publicToken.getWorkorderId() == null)
        {
            return null;
        }

        ProWorkorder workorder = proWorkorderMapper.selectProWorkorderByWorkorderId(publicToken.getWorkorderId());
        if (workorder == null || orderFlowMapper.isHistorical(workorder.getWorkorderId())
                || orderFlowMapper.byOrder(workorder.getWorkorderId()) != null)
        {
            // New-flow customer sharing needs its own scoped contract in a later phase.
            return null;
        }

        if ("CARD".equals(publicToken.getScope()) && publicToken.getCardId() != null)
        {
            return buildPublicCard(publicToken, workorder);
        }
        if (!"ORDER".equals(publicToken.getScope()) || publicToken.getCardId() != null)
        {
            return null;
        }
        return buildPublicOrder(publicToken, workorder);
    }

    @Override
    public BadgePublicLink publishOrder(Long workorderId, String webOrigin, String apiBaseUrl, String createBy)
    {
        orderFlowMapper.requireLegacyOrder(workorderId);
        ProWorkorder workorder = proWorkorderMapper.selectProWorkorderByWorkorderId(workorderId);
        if (workorder == null)
        {
            return null;
        }

        BadgePublicToken publicToken = badgePublicTokenMapper.selectActiveTokenByWorkorderId(workorderId);
        if (publicToken == null)
        {
            publicToken = new BadgePublicToken();
            publicToken.setToken(generateToken());
            publicToken.setWorkorderId(workorder.getWorkorderId());
            publicToken.setScope("ORDER");
            publicToken.setIsActive("Y");
            publicToken.setPublicTitle(firstNonBlank(workorder.getWorkorderName(), workorder.getWorkorderCode()));
            publicToken.setCreateBy(createBy);
            publicToken.setCreateTime(DateUtils.getNowDate());
            badgePublicTokenMapper.insertBadgePublicToken(publicToken);
        }

        return toPublicLink(publicToken, webOrigin, apiBaseUrl);
    }

    @Override
    public BadgePublicLink publishCard(Long cardId, String webOrigin, String apiBaseUrl, String createBy)
    {
        ProCard card = proCardMapper.selectProCardByCardId(cardId);
        if (card == null || card.getWorkorderId() == null)
        {
            return null;
        }

        orderFlowMapper.requireLegacyOrder(card.getWorkorderId());
        BadgePublicToken publicToken = badgePublicTokenMapper.selectActiveTokenByCardId(cardId);
        if (publicToken == null || !card.getWorkorderId().equals(publicToken.getWorkorderId()))
        {
            publicToken = new BadgePublicToken();
            publicToken.setToken(generateToken());
            publicToken.setWorkorderId(card.getWorkorderId());
            publicToken.setCardId(card.getCardId());
            publicToken.setScope("CARD");
            publicToken.setIsActive("Y");
            publicToken.setPublicTitle(firstNonBlank(card.getWorkorderName(), card.getItemName()));
            publicToken.setPublicStatus("In production");
            publicToken.setCreateBy(createBy);
            publicToken.setCreateTime(DateUtils.getNowDate());
            badgePublicTokenMapper.insertBadgePublicToken(publicToken);
        }

        return toPublicLink(publicToken, webOrigin, apiBaseUrl);
    }

    private BadgePublicLink toPublicLink(BadgePublicToken publicToken, String webOrigin, String apiBaseUrl)
    {
        String publicUrl = normalizeOrigin(webOrigin) + "/public/track/" + publicToken.getToken();
        BadgePublicLink link = new BadgePublicLink();
        link.setToken(publicToken.getToken());
        link.setPublicUrl(publicUrl);
        link.setIframeCode("<iframe src=\"" + publicUrl + "\" width=\"100%\" height=\"760\" frameborder=\"0\" loading=\"lazy\" style=\"border:0;max-width:100%;\"></iframe>");
        link.setQrCodeUrl(normalizeApiBase(apiBaseUrl) + "/badge/public/qrcode/" + publicToken.getToken()
                + "?target=" + urlEncode(publicUrl));
        return link;
    }

    private BadgePublicOrder buildPublicOrder(BadgePublicToken publicToken, ProWorkorder workorder)
    {
        BadgeOrderProgressBoard.OrderRow progress = selectProgressRow(workorder);

        BadgePublicOrder order = new BadgePublicOrder();
        order.setOrderNo(workorder.getWorkorderCode());
        order.setTitle(firstNonBlank(publicToken.getPublicTitle(), workorder.getWorkorderName(), workorder.getWorkorderCode()));
        order.setProductName(firstNonBlank(workorder.getProductName(), workorder.getWorkorderName()));
        order.setQuantity(workorder.getQuantity());
        order.setUnitName(firstNonBlank(workorder.getUnitName(), workorder.getUnitOfMeasure()));
        order.setDueDate(workorder.getRequestDate());
        order.setEtaDate(publicToken.getEtaDate());

        if (progress != null)
        {
            order.setPublicStatus(firstNonBlank(publicToken.getPublicStatus(), mapPublicStatus(progress, workorder.getStatus())));
            order.setLastUpdated(progress.getLastUpdated());
            order.setBatches(toPublicBatches(progress));
        }
        else
        {
            order.setPublicStatus(firstNonBlank(publicToken.getPublicStatus(), mapPublicStatus(workorder.getStatus())));
            order.setLastUpdated(latest(workorder.getUpdateTime(), workorder.getCreateTime()));
        }
        return order;
    }

    private BadgeOrderProgressBoard.OrderRow selectProgressRow(ProWorkorder workorder)
    {
        ProWorkorder query = new ProWorkorder();
        query.setWorkorderCode(workorder.getWorkorderCode());
        BadgeOrderProgressBoard board = badgeOrderProgressService.selectBoard(query);
        if (board == null || board.getRows() == null)
        {
            return null;
        }
        for (BadgeOrderProgressBoard.OrderRow row : board.getRows())
        {
            if (workorder.getWorkorderId().equals(row.getWorkorderId()))
            {
                return row;
            }
        }
        // The board supports partial code searches. A different row must never be shared.
        return null;
    }

    private List<BadgePublicOrder.Batch> toPublicBatches(BadgeOrderProgressBoard.OrderRow progress)
    {
        List<BadgePublicOrder.Batch> batches = new ArrayList<BadgePublicOrder.Batch>();
        BadgePublicOrder.Batch batch = new BadgePublicOrder.Batch();
        batch.setBatchNo(progress.getOrderNo());
        batch.setCurrentStep(firstNonBlank(progress.getCurrentDepartment(), "Not started"));

        List<BadgePublicOrder.Step> steps = new ArrayList<BadgePublicOrder.Step>();
        long seq = 1L;
        for (BadgeOrderProgressBoard.DepartmentProgress cell : progress.getDepartmentProgress().values())
        {
            BadgePublicOrder.Step step = new BadgePublicOrder.Step();
            step.setSeqNum(seq++);
            step.setStepName(cell.getDepartmentName());
            step.setStatus(cell.getStatus());
            steps.add(step);
        }
        batch.setSteps(steps);
        batches.add(batch);
        return batches;
    }

    private BadgePublicOrder buildPublicCard(BadgePublicToken token, ProWorkorder workorder)
    {
        ProCard card = proCardMapper.selectProCardByCardId(token.getCardId());
        if (card == null || !workorder.getWorkorderId().equals(card.getWorkorderId()))
        {
            return null;
        }

        BadgePublicOrder.Batch batch = new BadgePublicOrder.Batch();
        batch.setBatchNo(firstNonBlank(card.getBatchCode(), card.getCardCode()));
        batch.setSteps(selectSteps(card));
        batch.setCurrentStep(resolveCurrentStep(batch.getSteps()));

        BadgePublicOrder order = new BadgePublicOrder();
        order.setOrderNo(workorder.getWorkorderCode());
        order.setTitle(firstNonBlank(token.getPublicTitle(), card.getItemName(), batch.getBatchNo()));
        order.setProductName(card.getItemName());
        order.setQuantity(card.getQuantityTransfered());
        order.setUnitName(firstNonBlank(card.getUnitName(), card.getUnitOfMeasure()));
        order.setPublicStatus(firstNonBlank(token.getPublicStatus(), mapPublicStatus(card.getStatus())));
        order.setEtaDate(token.getEtaDate());
        order.setLastUpdated(latest(card.getUpdateTime(), card.getCreateTime()));
        order.setBatches(Collections.singletonList(batch));
        return order;
    }

    private List<BadgePublicOrder.Step> selectSteps(ProCard card)
    {
        ProCardProcess query = new ProCardProcess();
        query.setCardId(card.getCardId());
        List<ProCardProcess> processes = proCardProcessMapper.selectProCardProcessList(query);
        List<BadgePublicOrder.Step> steps = new ArrayList<BadgePublicOrder.Step>();
        for (ProCardProcess process : processes)
        {
            BadgePublicOrder.Step step = new BadgePublicOrder.Step();
            step.setSeqNum(process.getSeqNum());
            step.setStepName(process.getProcessName());
            step.setStatus(resolveStepStatus(process));
            steps.add(step);
        }
        steps.sort(Comparator.comparing(BadgePublicOrder.Step::getSeqNum, Comparator.nullsLast(Long::compareTo)));
        return steps;
    }

    private String resolveCurrentStep(List<BadgePublicOrder.Step> steps)
    {
        String lastCompleted = null;
        for (BadgePublicOrder.Step step : steps)
        {
            if ("IN_PROGRESS".equals(step.getStatus()))
            {
                return step.getStepName();
            }
            if ("DONE".equals(step.getStatus()))
            {
                lastCompleted = step.getStepName();
            }
        }
        return firstNonBlank(lastCompleted, "Not started");
    }

    private String resolveStepStatus(ProCardProcess process)
    {
        if (process.getOutputTime() != null)
        {
            return "DONE";
        }
        if (process.getInputTime() != null)
        {
            return "IN_PROGRESS";
        }
        return "NOT_STARTED";
    }

    private String mapPublicStatus(String internalStatus)
    {
        if ("FINISHED".equalsIgnoreCase(internalStatus))
        {
            return "Finished";
        }
        if ("CANCELED".equalsIgnoreCase(internalStatus))
        {
            return "Paused";
        }
        if ("PREPARE".equalsIgnoreCase(internalStatus))
        {
            return "Preparing";
        }
        return "In production";
    }

    private String mapPublicStatus(BadgeOrderProgressBoard.OrderRow progress, String internalStatus)
    {
        if ("FINISHED".equalsIgnoreCase(internalStatus) ||
                (progress.getProgressPercent() != null && progress.getProgressPercent() >= 100))
        {
            return "Finished";
        }
        if ("CANCELED".equalsIgnoreCase(internalStatus))
        {
            return "Paused";
        }
        if ("PREPARE".equalsIgnoreCase(internalStatus))
        {
            return "Preparing";
        }
        if (progress.getProgressPercent() != null && progress.getProgressPercent() > 0)
        {
            return "In production";
        }
        return "Waiting for production";
    }

    private String generateToken()
    {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String normalizeOrigin(String origin)
    {
        if (StringUtils.isBlank(origin))
        {
            return "";
        }
        while (origin.endsWith("/"))
        {
            origin = origin.substring(0, origin.length() - 1);
        }
        return origin;
    }

    private String normalizeApiBase(String apiBaseUrl)
    {
        if (StringUtils.isBlank(apiBaseUrl))
        {
            return "";
        }
        while (apiBaseUrl.endsWith("/"))
        {
            apiBaseUrl = apiBaseUrl.substring(0, apiBaseUrl.length() - 1);
        }
        return apiBaseUrl;
    }

    private String urlEncode(String value)
    {
        try
        {
            return java.net.URLEncoder.encode(value, "UTF-8");
        }
        catch (java.io.UnsupportedEncodingException e)
        {
            return value;
        }
    }

    private Date latest(Date current, Date... candidates)
    {
        Date value = current;
        for (Date candidate : candidates)
        {
            if (candidate != null && (value == null || candidate.after(value)))
            {
                value = candidate;
            }
        }
        return value;
    }

    private String firstNonBlank(String... values)
    {
        for (String value : values)
        {
            if (StringUtils.isNotBlank(value))
            {
                return value;
            }
        }
        return null;
    }
}
