package com.forgeflow.mes.pro.service.impl;

import java.util.List;
import com.forgeflow.common.utils.DateUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.forgeflow.mes.pro.mapper.ProWorkorderBomMapper;
import com.forgeflow.mes.pro.domain.ProWorkorderBom;
import com.forgeflow.mes.pro.service.IProWorkorderBomService;

/**
 * 生产工单BOM组成Service业务层处理
 * 
 * @author ForgeFlow contributors
 * @date 2022-05-09
 */
@Service
public class ProWorkorderBomServiceImpl implements IProWorkorderBomService 
{
    @Autowired
    private ProWorkorderBomMapper proWorkorderBomMapper;
    @Autowired
    private com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper flows;

    private void requireLegacyLine(Long lineId) {
        ProWorkorderBom existing = proWorkorderBomMapper.selectProWorkorderBomByLineId(lineId);
        if (existing != null) flows.requireLegacyOrder(existing.getWorkorderId());
    }

    /**
     * 查询生产工单BOM组成
     * 
     * @param lineId 生产工单BOM组成主键
     * @return 生产工单BOM组成
     */
    @Override
    public ProWorkorderBom selectProWorkorderBomByLineId(Long lineId)
    {
        return proWorkorderBomMapper.selectProWorkorderBomByLineId(lineId);
    }

    /**
     * 查询生产工单BOM组成列表
     * 
     * @param proWorkorderBom 生产工单BOM组成
     * @return 生产工单BOM组成
     */
    @Override
    public List<ProWorkorderBom> selectProWorkorderBomList(ProWorkorderBom proWorkorderBom)
    {
        return proWorkorderBomMapper.selectProWorkorderBomList(proWorkorderBom);
    }

    /**
     * 新增生产工单BOM组成
     * 
     * @param proWorkorderBom 生产工单BOM组成
     * @return 结果
     */
    @Override
    public int insertProWorkorderBom(ProWorkorderBom proWorkorderBom)
    {
        flows.requireLegacyOrder(proWorkorderBom.getWorkorderId());
        proWorkorderBom.setCreateTime(DateUtils.getNowDate());
        return proWorkorderBomMapper.insertProWorkorderBom(proWorkorderBom);
    }

    /**
     * 修改生产工单BOM组成
     * 
     * @param proWorkorderBom 生产工单BOM组成
     * @return 结果
     */
    @Override
    public int updateProWorkorderBom(ProWorkorderBom proWorkorderBom)
    {
        requireLegacyLine(proWorkorderBom.getLineId());
        flows.requireLegacyOrder(proWorkorderBom.getWorkorderId());
        proWorkorderBom.setUpdateTime(DateUtils.getNowDate());
        return proWorkorderBomMapper.updateProWorkorderBom(proWorkorderBom);
    }

    /**
     * 批量删除生产工单BOM组成
     * 
     * @param lineIds 需要删除的生产工单BOM组成主键
     * @return 结果
     */
    @Override
    public int deleteProWorkorderBomByLineIds(Long[] lineIds)
    {
        for (Long lineId : lineIds) requireLegacyLine(lineId);
        return proWorkorderBomMapper.deleteProWorkorderBomByLineIds(lineIds);
    }

    /**
     * 删除生产工单BOM组成信息
     * 
     * @param lineId 生产工单BOM组成主键
     * @return 结果
     */
    @Override
    public int deleteProWorkorderBomByLineId(Long lineId)
    {
        requireLegacyLine(lineId);
        return proWorkorderBomMapper.deleteProWorkorderBomByLineId(lineId);
    }

    @Override
    public int deleteProWorkorderBomByWorkorderId(Long workorderId) {
        flows.requireLegacyOrder(workorderId);
        return proWorkorderBomMapper.deleteProWorkorderBomByWorkorderId(workorderId);
    }
}
