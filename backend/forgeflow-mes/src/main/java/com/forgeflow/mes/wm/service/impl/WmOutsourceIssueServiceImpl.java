package com.forgeflow.mes.wm.service.impl;

import java.util.List;

import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.utils.DateUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.wm.domain.tx.IssueTxBean;
import com.forgeflow.mes.wm.domain.tx.OutsourceIssueTxBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.forgeflow.mes.wm.mapper.WmOutsourceIssueMapper;
import com.forgeflow.mes.wm.domain.WmOutsourceIssue;
import com.forgeflow.mes.wm.service.IWmOutsourceIssueService;

/**
 * 外协领料单头Service业务层处理
 *
 * @author ForgeFlow contributors
 * @date 2023-10-30
 */
@Service
public class WmOutsourceIssueServiceImpl implements IWmOutsourceIssueService {

    @Autowired
    private WmOutsourceIssueMapper wmOutsourceIssueMapper;

    /**
     * 查询外协领料单头
     *
     * @param issueId 外协领料单头主键
     * @return 外协领料单头
     */
    @Override
    public WmOutsourceIssue selectWmOutsourceIssueByIssueId(Long issueId) {
        return wmOutsourceIssueMapper.selectWmOutsourceIssueByIssueId(issueId);
    }

    /**
     * 查询外协领料单头列表
     *
     * @param wmOutsourceIssue 外协领料单头
     * @return 外协领料单头
     */
    @Override
    public List<WmOutsourceIssue> selectWmOutsourceIssueList(WmOutsourceIssue wmOutsourceIssue) {
        return wmOutsourceIssueMapper.selectWmOutsourceIssueList(wmOutsourceIssue);
    }

    /**
     * 新增外协领料单头
     *
     * @param wmOutsourceIssue 外协领料单头
     * @return 结果
     */
    @Override
    public int insertWmOutsourceIssue(WmOutsourceIssue wmOutsourceIssue) {
        wmOutsourceIssue.setCreateTime(DateUtils.getNowDate());
        return wmOutsourceIssueMapper.insertWmOutsourceIssue(wmOutsourceIssue);
    }

    /**
     * 修改外协领料单头
     *
     * @param wmOutsourceIssue 外协领料单头
     * @return 结果
     */
    @Override
    public int updateWmOutsourceIssue(WmOutsourceIssue wmOutsourceIssue) {
        wmOutsourceIssue.setUpdateTime(DateUtils.getNowDate());
        return wmOutsourceIssueMapper.updateWmOutsourceIssue(wmOutsourceIssue);
    }

    /**
     * 批量删除外协领料单头
     *
     * @param issueIds 需要删除的外协领料单头主键
     * @return 结果
     */
    @Override
    public int deleteWmOutsourceIssueByIssueIds(Long[] issueIds) {
        return wmOutsourceIssueMapper.deleteWmOutsourceIssueByIssueIds(issueIds);
    }

    /**
     * 删除外协领料单头信息
     *
     * @param issueId 外协领料单头主键
     * @return 结果
     */
    @Override
    public int deleteWmOutsourceIssueByIssueId(Long issueId) {
        return wmOutsourceIssueMapper.deleteWmOutsourceIssueByIssueId(issueId);
    }

    @Override
    public List<OutsourceIssueTxBean> getTxBeans(Long issueId) {
        return wmOutsourceIssueMapper.getTxBeans(issueId);
    }

    @Override
    public String checkIssueCodeUnique(WmOutsourceIssue wmOutsourceIssue) {
        WmOutsourceIssue outsourceIssue = wmOutsourceIssueMapper.checkIssueCodeUnique(wmOutsourceIssue);
        Long issueId = wmOutsourceIssue.getIssueId() == null ? -1L : wmOutsourceIssue.getIssueId();
        if (StringUtils.isNotNull(outsourceIssue) && outsourceIssue.getIssueId().longValue() != issueId.longValue()) {
            return UserConstants.NOT_UNIQUE;
        }
        return UserConstants.UNIQUE;
    }
}
