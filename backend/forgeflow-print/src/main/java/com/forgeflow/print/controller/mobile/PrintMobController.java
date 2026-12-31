package com.forgeflow.print.controller.mobile;

import cn.hutool.core.collection.CollectionUtil;
import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.dv.domain.DvMachinery;
import com.forgeflow.mes.dv.service.IDvMachineryService;
import com.forgeflow.mes.md.domain.MdItem;
import com.forgeflow.mes.md.service.IMdItemService;
import com.forgeflow.mes.pro.domain.ProCard;
import com.forgeflow.mes.pro.domain.ProRouteProcess;
import com.forgeflow.mes.pro.domain.ProRouteProduct;
import com.forgeflow.mes.pro.mapper.ProRouteMapper;
import com.forgeflow.mes.pro.mapper.ProRouteProductMapper;
import com.forgeflow.mes.pro.service.IProCardService;
import com.forgeflow.mes.pro.service.IProRouteProcessService;
import com.forgeflow.mes.wm.domain.WmBarcode;
import com.forgeflow.mes.wm.service.IWmBarcodeService;
import com.forgeflow.print.domain.PrintBarcodeModel;
import com.forgeflow.print.domain.PrintPrinterConfig;
import com.forgeflow.print.protocol.PrintMessageProto;
import com.forgeflow.print.server.PrintClientInfoMessageHandler;
import com.forgeflow.print.server.PrintServerDefaultHandler;
import com.forgeflow.print.service.IPrintPrinterConfigService;
import com.forgeflow.print.service.IPrintService;
import io.netty.channel.Channel;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.SocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * @author ForgeFlow contributors
 * @description
 * @date 2024/11/25
 */
@Api("标签打印机查询接口")
@RestController
@RequestMapping("/mobile/print/barcodePrint")
public class PrintMobController extends BaseController {

    @Autowired
    private IPrintService iPrintService;

    /**
     * 条码打印公共接口
     *
     * @param printBarcodeModel
     * @return
     */
    @PostMapping("/printing")
    public AjaxResult printBarcodeLabel(@RequestBody PrintBarcodeModel printBarcodeModel) {
        Map<String, Object> result = iPrintService.printLabel(printBarcodeModel);
        String clientIp = "";
        PrintMessageProto.Printer msg = null;
        if (!"SUCESS".equals(result.get("msg"))) {
            return AjaxResult.error(result.get("data").toString());
        } else {
            clientIp = result.get("clientIp").toString();
            msg = (PrintMessageProto.Printer) result.get("data");
        }
        // 获取信道数据并发送消息对象给指定打印机客户端
        //打印机名称和打印机客户端地址映射   一对一关系
        ConcurrentHashMap<String, SocketAddress> socketAddress = PrintClientInfoMessageHandler.socketAddressMap;
        //根据客户端和通道信息
        ConcurrentHashMap<SocketAddress, Channel> channels = PrintServerDefaultHandler.chanelMap;
        if (channels.isEmpty()
                || socketAddress.isEmpty()
                || socketAddress.get(clientIp) == null
                || channels.get(socketAddress.get(clientIp)) == null) {
            return AjaxResult.error("打印机客户端连接异常" + "(" + clientIp + ")");
        }
        Channel channel = channels.get(socketAddress.get(clientIp));
        channel.writeAndFlush(msg);
        return AjaxResult.success("打印成功");
    }

}
