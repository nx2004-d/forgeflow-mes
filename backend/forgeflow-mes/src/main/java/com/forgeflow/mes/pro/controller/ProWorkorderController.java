package com.forgeflow.mes.pro.controller;

import cn.hutool.core.collection.CollUtil;
import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.page.TableDataInfo;
import com.forgeflow.common.enums.BusinessType;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.common.utils.poi.ExcelUtil;
import com.forgeflow.mes.badge.mapper.BadgePublicTokenMapper;
import com.forgeflow.mes.md.domain.MdItemBatchConfig;
import com.forgeflow.mes.md.domain.MdProductBom;
import com.forgeflow.mes.md.service.IMdItemBatchConfigService;
import com.forgeflow.mes.md.service.IMdProductBomService;
import com.forgeflow.mes.pro.domain.ProCard;
import com.forgeflow.mes.pro.domain.ProCardProcess;
import com.forgeflow.mes.pro.domain.ProFeedback;
import com.forgeflow.mes.pro.domain.ProTask;
import com.forgeflow.mes.pro.domain.ProTaskIssue;
import com.forgeflow.mes.pro.domain.ProTransOrder;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.domain.ProWorkorderBom;
import com.forgeflow.mes.pro.service.IProCardProcessService;
import com.forgeflow.mes.pro.service.IProCardService;
import com.forgeflow.mes.pro.service.IProFeedbackService;
import com.forgeflow.mes.pro.service.IProTaskService;
import com.forgeflow.mes.pro.service.IProTaskIssueService;
import com.forgeflow.mes.pro.service.IProTransOrderService;
import com.forgeflow.mes.pro.service.IProWorkorderBomService;
import com.forgeflow.mes.pro.service.IProWorkorderService;
import com.forgeflow.mes.wm.utils.WmBarCodeUtil;
import io.swagger.annotations.ApiOperation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletResponse;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 生产工单Controller
 *
 * @author ForgeFlow contributors
 * @date 2022-05-09
 */
@RestController
@RequestMapping("/mes/pro/workorder")
public class ProWorkorderController extends BaseController
{
    private static final Long DEFAULT_BADGE_PRODUCT_ID = 10022L;
    private static final String DEFAULT_BADGE_PRODUCT_CODE = "CUSTOM-ORDER";
    private static final String DEFAULT_BADGE_PRODUCT_NAME = "Custom Order";
    private static final String DEFAULT_BADGE_UNIT_CODE = "PCS";
    private static final String DEFAULT_BADGE_UNIT_NAME = "个";

    @Autowired
    private com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper orderFlowMapper;

    @Autowired
    private IProWorkorderService proWorkorderService;

    @Autowired
    private IProWorkorderBomService proWorkorderBomService;

    @Autowired
    private IMdProductBomService mdProductBomService;

    @Autowired
    private IMdItemBatchConfigService mdItemBatchConfigService;

    @Autowired
    private IProTaskService proTaskService;

    @Autowired
    private IProFeedbackService proFeedbackService;

    @Autowired
    private IProCardService proCardService;

    @Autowired
    private IProCardProcessService proCardProcessService;

    @Autowired
    private IProTaskIssueService proTaskIssueService;

    @Autowired
    private IProTransOrderService proTransOrderService;

    @Autowired
    private BadgePublicTokenMapper badgePublicTokenMapper;

    @Autowired
    private WmBarCodeUtil wmBarCodeUtil;

    /**
     * 查询生产工单列表
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    @GetMapping("/list")
    public TableDataInfo list(ProWorkorder proWorkorder)
    {
        startPage();
        List<ProWorkorder> list = proWorkorderService.selectProWorkorderList(proWorkorder);
        return getDataTable(list);
    }

    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    @GetMapping("/listWithTaskJson")
    public TableDataInfo listWithTaskJson(ProWorkorder proWorkorder){
        startPage();
        List<ProWorkorder> list = proWorkorderService.selectProWorkorderList(proWorkorder);
        Iterator<ProWorkorder> iterator = list.iterator();
        while (iterator.hasNext()){
            ProWorkorder workorder = iterator.next();
            List<ProTask> tasks = proTaskService.selectProTaskProcessViewByWorkorder(workorder.getWorkorderId());
            workorder.setTasks(tasks);
        }
        return getDataTable(list);
    }

    /**
     * 导出生产工单列表
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:export')")
    @Log(title = "生产工单", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(HttpServletResponse response, ProWorkorder proWorkorder)
    {
        List<ProWorkorder> list = proWorkorderService.selectProWorkorderList(proWorkorder);
        ExcelUtil<ProWorkorder> util = new ExcelUtil<ProWorkorder>(ProWorkorder.class);
        util.exportExcel(response, list, "生产工单数据");
    }

    /**
     * 获取生产工单详细信息
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:query')")
    @GetMapping(value = "/{workorderId}")
    public AjaxResult getInfo(@PathVariable("workorderId") Long workorderId)
    {
        return AjaxResult.success(proWorkorderService.selectProWorkorderByWorkorderId(workorderId));
    }

    /**
     * 新增生产工单
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:add')")
    @Log(title = "生产工单", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@RequestBody ProWorkorder proWorkorder)
    {
        return AjaxResult.error(409, "请使用新版开单核对生产流水号和图稿，补产请从原单申请");
    }

    /**
     * 修改生产工单
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:edit')")
    @Log(title = "生产工单", businessType = BusinessType.UPDATE)
    @Transactional
    @PutMapping
    public AjaxResult edit(@RequestBody ProWorkorder proWorkorder)
    {
        orderFlowMapper.requireUnsplitOrderForEdit(proWorkorder.getWorkorderId());
        normalizeBadgeOrder(proWorkorder);
        if(UserConstants.NOT_UNIQUE.equals(proWorkorderService.checkWorkorderCodeUnique(proWorkorder))){
            return AjaxResult.error("订单编号已存在！");
        }

        //效验产品的批次属性是否有客户，有则客户必选
        MdItemBatchConfig batchConfig = mdItemBatchConfigService.getMdItemBatchConfigByItemId(proWorkorder.getProductId());
        if(StringUtils.isNotNull(batchConfig) && UserConstants.YES.equals(batchConfig.getClientFlag()) && StringUtils.isNull(proWorkorder.getClientId())){
            return AjaxResult.error("当前订单的产品批次属性包含客户信息，客户必选！");
        }

        ProWorkorder workorder = proWorkorderService.selectProWorkorderByWorkorderId(proWorkorder.getWorkorderId());

        int ret =proWorkorderService.updateProWorkorder(proWorkorder);
        //如果是产品和数量发生变化则需要重新生成BOM组成
        if(ret >0){
            if(!Objects.equals(workorder.getProductId(), proWorkorder.getProductId()) ||
                    isQuantityChanged(workorder.getQuantity(), proWorkorder.getQuantity())){
                removeBomLine(proWorkorder.getWorkorderId());
                generateBomLine(proWorkorder.getWorkorderId());
            }
        }

        return toAjax(ret);
    }

    private void normalizeBadgeOrder(ProWorkorder proWorkorder){
        if(StringUtils.isEmpty(proWorkorder.getWorkorderType())){
            proWorkorder.setWorkorderType("SELF");
        }
        if(StringUtils.isEmpty(proWorkorder.getOrderSource())){
            proWorkorder.setOrderSource("ORDER");
        }
        if(StringUtils.isNull(proWorkorder.getProductId())){
            proWorkorder.setProductId(DEFAULT_BADGE_PRODUCT_ID);
        }
        if(StringUtils.isEmpty(proWorkorder.getProductCode())){
            proWorkorder.setProductCode(DEFAULT_BADGE_PRODUCT_CODE);
        }
        if(StringUtils.isEmpty(proWorkorder.getProductName())){
            proWorkorder.setProductName(DEFAULT_BADGE_PRODUCT_NAME);
        }
        if(StringUtils.isEmpty(proWorkorder.getUnitOfMeasure())){
            proWorkorder.setUnitOfMeasure(DEFAULT_BADGE_UNIT_CODE);
        }
        if(StringUtils.isEmpty(proWorkorder.getUnitName())){
            proWorkorder.setUnitName(DEFAULT_BADGE_UNIT_NAME);
        }
    }

    private boolean isQuantityChanged(BigDecimal oldQuantity, BigDecimal newQuantity){
        if(oldQuantity == null || newQuantity == null){
            return !Objects.equals(oldQuantity, newQuantity);
        }
        return oldQuantity.compareTo(newQuantity) != 0;
    }

    /**
     * 删除生产工单
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:remove')")
    @Log(title = "生产工单", businessType = BusinessType.DELETE)
	@DeleteMapping("/{workorderIds}")
    @Transactional
    public AjaxResult remove(@PathVariable Long[] workorderIds)
    {
        if(workorderIds == null || workorderIds.length == 0){
            return AjaxResult.error("请选择要删除的订单！");
        }
        LinkedHashSet<Long> idsToDelete = new LinkedHashSet<>();
        for (Long id : workorderIds) {
            collectWorkorderIdsForDelete(id, idsToDelete);
        }
        if(idsToDelete.isEmpty()){
            return AjaxResult.success();
        }
        for (Long id : idsToDelete) orderFlowMapper.requireLegacyOrder(id);
        deleteRelatedWorkorderData(idsToDelete);
        return toAjax(proWorkorderService.deleteProWorkorderByWorkorderIds(toLongArray(idsToDelete)));
    }

    private void collectWorkorderIdsForDelete(Long workorderId, Set<Long> idsToDelete){
        if(workorderId == null || idsToDelete.contains(workorderId)){
            return;
        }
        ProWorkorder workorder = proWorkorderService.selectProWorkorderByWorkorderId(workorderId);
        if(workorder == null){
            return;
        }
        idsToDelete.add(workorderId);
        List<ProWorkorder> children = proWorkorderService.selectProWorkorderListByParentId(workorderId);
        if(!CollectionUtils.isEmpty(children)){
            for(ProWorkorder child : children){
                collectWorkorderIdsForDelete(child.getWorkorderId(), idsToDelete);
            }
        }
    }

    private void deleteRelatedWorkorderData(Set<Long> workorderIds){
        List<Long> workorderIdList = new ArrayList<>(workorderIds);
        badgePublicTokenMapper.deleteByWorkorderIds(workorderIdList);
        deleteFeedbacks(workorderIdList);
        deleteTaskIssues(workorderIdList);
        deleteTransOrders(workorderIdList);
        deleteCards(workorderIdList);
        deleteTasks(workorderIdList);
        for(Long workorderId : workorderIds){
            removeBomLine(workorderId);
        }
    }

    private void deleteFeedbacks(List<Long> workorderIds){
        if(CollectionUtils.isEmpty(workorderIds)){
            return;
        }
        List<ProFeedback> feedbacks = proFeedbackService.selectByWorkorderIds(workorderIds);
        List<Long> recordIds = feedbacks.stream()
                .map(ProFeedback::getRecordId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        if(!recordIds.isEmpty()){
            proFeedbackService.deleteProFeedbackByRecordIds(toLongArray(recordIds));
        }
    }

    private void deleteTaskIssues(List<Long> workorderIds){
        List<Long> recordIds = new ArrayList<>();
        for(Long workorderId : workorderIds){
            ProTaskIssue query = new ProTaskIssue();
            query.setWorkorderId(workorderId);
            List<ProTaskIssue> issues = proTaskIssueService.selectProTaskIssueList(query);
            if(!CollectionUtils.isEmpty(issues)){
                recordIds.addAll(issues.stream()
                        .map(ProTaskIssue::getRecordId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList()));
            }
        }
        if(!recordIds.isEmpty()){
            proTaskIssueService.deleteProTaskIssueByRecordIds(toLongArray(recordIds));
        }
    }

    private void deleteTransOrders(List<Long> workorderIds){
        List<Long> transOrderIds = new ArrayList<>();
        for(Long workorderId : workorderIds){
            ProTransOrder query = new ProTransOrder();
            query.setWorkorderId(workorderId);
            List<ProTransOrder> transOrders = proTransOrderService.selectProTransOrderList(query);
            if(!CollectionUtils.isEmpty(transOrders)){
                transOrderIds.addAll(transOrders.stream()
                        .map(ProTransOrder::getTransOrderId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList()));
            }
        }
        if(!transOrderIds.isEmpty()){
            proTransOrderService.deleteProTransOrderByTransOrderIds(toLongArray(transOrderIds));
        }
    }

    private void deleteCards(List<Long> workorderIds){
        List<Long> cardIds = new ArrayList<>();
        for(Long workorderId : workorderIds){
            ProCard query = new ProCard();
            query.setWorkorderId(workorderId);
            List<ProCard> cards = proCardService.selectProCardList(query);
            if(!CollectionUtils.isEmpty(cards)){
                cardIds.addAll(cards.stream()
                        .map(ProCard::getCardId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList()));
            }
        }
        if(!cardIds.isEmpty()){
            deleteCardProcesses(cardIds);
            proCardService.deleteProCardByCardIds(toLongArray(cardIds));
        }
    }

    private void deleteCardProcesses(List<Long> cardIds){
        List<Long> recordIds = new ArrayList<>();
        for(Long cardId : cardIds){
            ProCardProcess query = new ProCardProcess();
            query.setCardId(cardId);
            List<ProCardProcess> processes = proCardProcessService.selectProCardProcessList(query);
            if(!CollectionUtils.isEmpty(processes)){
                recordIds.addAll(processes.stream()
                        .map(ProCardProcess::getRecordId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList()));
            }
        }
        if(!recordIds.isEmpty()){
            proCardProcessService.deleteProCardProcessByRecordIds(toLongArray(recordIds));
        }
    }

    private void deleteTasks(List<Long> workorderIds){
        List<Long> taskIds = new ArrayList<>();
        for(Long workorderId : workorderIds){
            ProTask query = new ProTask();
            query.setWorkorderId(workorderId);
            List<ProTask> tasks = proTaskService.selectProTaskList(query);
            if(!CollectionUtils.isEmpty(tasks)){
                taskIds.addAll(tasks.stream()
                        .map(ProTask::getTaskId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList()));
            }
        }
        if(!taskIds.isEmpty()){
            proTaskService.deleteProTaskByTaskIds(toLongArray(taskIds));
        }
    }

    private Long[] toLongArray(Collection<Long> ids){
        return ids.toArray(new Long[0]);
    }

    /**
     * 根据生产工单中的产品生成BOM物料行
     * @param workorderId
     */
    private void generateBomLine(Long workorderId){
        //先根据ID找到对应的产品
        ProWorkorder workorder = proWorkorderService.selectProWorkorderByWorkorderId(workorderId);

        //根据产品找到BOM组成
        MdProductBom param = new MdProductBom();
        param.setItemId(workorder.getProductId());
        List<MdProductBom> boms = mdProductBomService.selectMdProductBomList(param);

        //生成BOM数据
        BigDecimal orderQuantitiy = workorder.getQuantity();
        if(CollUtil.isNotEmpty(boms)){
            for (MdProductBom bom:boms
                 ) {
                ProWorkorderBom workorderBom = new ProWorkorderBom();
                workorderBom.setWorkorderId(workorderId);
                workorderBom.setItemId(bom.getBomItemId());
                workorderBom.setItemCode(bom.getBomItemCode());
                workorderBom.setItemName(bom.getBomItemName());
                workorderBom.setItemSpc(bom.getBomItemSpec());
                workorderBom.setItemOrProduct(bom.getItemOrProduct());
                workorderBom.setUnitOfMeasure(bom.getUnitOfMeasure());
                workorderBom.setUnitName(bom.getUnitName());
                workorderBom.setQuantity(orderQuantitiy.multiply(bom.getQuantity()));
                proWorkorderBomService.insertProWorkorderBom(workorderBom);
            }
        }
    }

    /**
     * 删除当前工单下所有BOM组成
     * @param workorderId
     */
    private void removeBomLine(Long workorderId){
        ProWorkorderBom param = new ProWorkorderBom();
        param.setWorkorderId(workorderId);
        proWorkorderBomService.deleteProWorkorderBomByWorkorderId(workorderId);
    }

    /**
     * 获取当前工单的物料需求清单
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    @GetMapping("/listItems")
    public TableDataInfo listItemss(ProWorkorder proWorkorder)
    {
        List<MdProductBom> result = new ArrayList<MdProductBom>();
        ProWorkorderBom param = new ProWorkorderBom();
        param.setWorkorderId(proWorkorder.getWorkorderId());
        List<ProWorkorderBom> boms = proWorkorderBomService.selectProWorkorderBomList(param);
        if(!CollectionUtils.isEmpty(boms)){
            for ( ProWorkorderBom bom: boms
                 ) {
                MdProductBom theBom = new MdProductBom();
                theBom.setBomItemId(bom.getItemId());
                theBom.setBomItemName(bom.getItemName());
                theBom.setBomItemCode(bom.getItemCode());
                theBom.setItemOrProduct(bom.getItemOrProduct());
                theBom.setUnitOfMeasure(bom.getUnitOfMeasure());
                theBom.setUnitName(bom.getUnitName());
                theBom.setBomItemSpec(bom.getItemSpc());
                theBom.setQuantity(bom.getQuantity());
                result.addAll(getBoms(theBom,bom.getQuantity(),0));
            }
        }
        TableDataInfo dataTable = getDataTable(result);
        List<MdProductBom> rows = (List<MdProductBom>) dataTable.getRows();
        // 使用Map来合并对象
        Map<String, MdProductBom> map = new HashMap<>();
        for (MdProductBom bom : rows) {
            String bomItemCode = bom.getBomItemCode();
            if (map.containsKey(bomItemCode)) {
                MdProductBom existingObj = map.get(bomItemCode);
                existingObj.setQuantity(existingObj.getQuantity().add(bom.getQuantity()) );
            } else {
                map.put(bomItemCode, bom);
            }
        }
        // 从Map中获取去重且合并后的对象集合
        Collection<MdProductBom> mergedCollection = map.values();
        // （可选）将结果转换回List
        List<MdProductBom> mergedList = mergedCollection.stream().collect(Collectors.toList());
        dataTable.setRows(mergedList);
        return dataTable;
    }

    private List<MdProductBom> getBoms(MdProductBom item,BigDecimal quantity,int count){
        MdProductBom param = new MdProductBom();
        List<MdProductBom> results = new ArrayList<MdProductBom>();
        if(count >20){
            return results;
        }
        param.setItemId(item.getBomItemId());
        List<MdProductBom> boms = mdProductBomService.selectMdProductBomList(param);
        if(CollUtil.isNotEmpty(boms)){
            //最多20层依赖
            count ++;
            for (MdProductBom bomItem: boms
                 ) {
                bomItem.setQuantity(quantity.multiply(bomItem.getQuantity()));
                results.addAll(getBoms(bomItem,bomItem.getQuantity(),count));
            }
        }else{
            results.add(item);
        }
        return results;
    }


    /**
     * 完成工单
     * @param workorderId
     * @return
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:edit')")
    @Log(title = "生产工单", businessType = BusinessType.UPDATE)
    @Transactional
    @PutMapping("/finish/{workorderId}")
    public AjaxResult dofinish(@PathVariable Long workorderId){
        orderFlowMapper.requireLegacyOrder(workorderId);
        ProWorkorder workorder = proWorkorderService.selectProWorkorderByWorkorderId(workorderId);

        //将此工单下所有的生产任务状态设置为已完成
        ProTask param = new ProTask();
        param.setWorkorderId(workorderId);
        List<ProTask> tasks = proTaskService.selectProTaskList(param);
        if(!CollectionUtils.isEmpty(tasks)){
            for (ProTask task:tasks
                 ) {
                task.setStatus(UserConstants.ORDER_STATUS_FINISHED);
                task.setFinishDate(new Date());
                proTaskService.updateProTask(task);
            }
        }

        workorder.setStatus(UserConstants.ORDER_STATUS_FINISHED); //更新工单的状态
        workorder.setFinishDate(new Date());
        proWorkorderService.updateProWorkorder(workorder);
        return AjaxResult.success();
    }

    /**
     * 取消工单
     * @param workorderId
     * @return
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:edit')")
    @Log(title = "生产工单", businessType = BusinessType.UPDATE)
    @Transactional
    @PutMapping("/cancel/{workorderId}")
    public AjaxResult doCancel(@PathVariable Long workorderId){
        orderFlowMapper.requireLegacyOrder(workorderId);
        ProWorkorder workorder = proWorkorderService.selectProWorkorderByWorkorderId(workorderId);

        //将此工单下所有的生产任务状态设置为取消
        ProTask param = new ProTask();
        param.setWorkorderId(workorderId);
        List<ProTask> tasks = proTaskService.selectProTaskList(param);
        if(!CollectionUtils.isEmpty(tasks)){
            for (ProTask task:tasks
            ) {
                task.setStatus(UserConstants.ORDER_STATUS_CANCELED);
                task.setCancelDate(new Date());
                proTaskService.updateProTask(task);
            }
        }

        workorder.setStatus(UserConstants.ORDER_STATUS_CANCELED); //更新工单的状态
        workorder.setCancelDate(new Date());
        proWorkorderService.updateProWorkorder(workorder);
        return AjaxResult.success();
    }


    /**
     * 首页生产工单查询
     * @param proWorkorder
     * @return
     */
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    @GetMapping("/getHomeList")
    public AjaxResult getHomeList(ProWorkorder proWorkorder) {
        return proWorkorderService.getHomeList(proWorkorder);
    }

}
