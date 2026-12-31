package com.forgeflow.print.domain.vo;

import com.forgeflow.mes.md.domain.MdWorkshop;
import com.forgeflow.mes.md.domain.MdWorkstation;
import lombok.Data;

import java.util.List;

@Data
public class ClientDictVO {

    // 车间列表
    private List<MdWorkshop> workshopList;

    // 工作站列表
    private List<MdWorkstation> workstations;

}
