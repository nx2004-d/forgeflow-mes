package com.forgeflow.mes.pro.controller.vo;

import com.forgeflow.mes.pro.domain.ProWorkorder;
import lombok.Data;

import java.util.List;

@Data
public class ProWorkorderHomeVO extends ProWorkorder {

    private List<ProRouteHomeVO> routeHomg;

}
