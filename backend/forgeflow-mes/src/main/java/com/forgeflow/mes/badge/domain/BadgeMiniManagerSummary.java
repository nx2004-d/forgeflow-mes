package com.forgeflow.mes.badge.domain;

/**
 * Compact order counters for the mobile management dashboard.
 */
public class BadgeMiniManagerSummary
{
    private Long totalOrders;
    private Long pendingOrders;
    private Long inProgressOrders;
    private Long finishedOrders;
    private Long reworkOrders;
    private Long overdueOrders;

    public Long getTotalOrders()
    {
        return totalOrders;
    }

    public void setTotalOrders(Long totalOrders)
    {
        this.totalOrders = totalOrders;
    }

    public Long getPendingOrders()
    {
        return pendingOrders;
    }

    public void setPendingOrders(Long pendingOrders)
    {
        this.pendingOrders = pendingOrders;
    }

    public Long getInProgressOrders()
    {
        return inProgressOrders;
    }

    public void setInProgressOrders(Long inProgressOrders)
    {
        this.inProgressOrders = inProgressOrders;
    }

    public Long getFinishedOrders()
    {
        return finishedOrders;
    }

    public void setFinishedOrders(Long finishedOrders)
    {
        this.finishedOrders = finishedOrders;
    }

    public Long getReworkOrders()
    {
        return reworkOrders;
    }

    public void setReworkOrders(Long reworkOrders)
    {
        this.reworkOrders = reworkOrders;
    }

    public Long getOverdueOrders()
    {
        return overdueOrders;
    }

    public void setOverdueOrders(Long overdueOrders)
    {
        this.overdueOrders = overdueOrders;
    }
}
