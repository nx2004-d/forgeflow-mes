package com.forgeflow.print.service;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.print.domain.PrintClient;

import java.util.List;

public interface IPrintClientService {
    List<PrintClient> getClientList(PrintClient client);

    AjaxResult insertClient(PrintClient client);

    AjaxResult selectClientById(Long clientId);

    AjaxResult updateClient(PrintClient client);

    AjaxResult remove(String clientIds);

    AjaxResult getWorkshopAndWorkstation();

    AjaxResult getAll();
}
