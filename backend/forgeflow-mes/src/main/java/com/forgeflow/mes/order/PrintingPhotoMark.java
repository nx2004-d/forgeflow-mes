package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

final class PrintingPhotoMark {
    final String productionType, designMode, captureBatchId;
    final List<Long> targets;

    private PrintingPhotoMark(String productionType, String designMode, String captureBatchId, List<Long> targets) {
        this.productionType = productionType; this.designMode = designMode;
        this.captureBatchId = captureBatchId; this.targets = targets;
    }

    static PrintingPhotoMark parse(long entry, String type, String mode, String targetIds, String batch) {
        if (type == null && mode == null && targetIds == null && batch == null) return null;
        if ((!"SAMPLE".equals(type) && !"BULK".equals(type)) || (!"SINGLE".equals(mode) && !"MULTI".equals(mode))) {
            throw new ServiceException("请选择打样或大货，并选择单图号或多图号", 400);
        }
        if (targetIds == null || targetIds.isEmpty() || targetIds.length() > 640) throw new ServiceException("请选择照片对应的实际订单", 400);
        Set<Long> orders = new TreeSet<>();
        for (String raw : targetIds.split(",", -1)) {
            try {
                if (!raw.matches("[1-9][0-9]{0,18}") || !orders.add(Long.parseLong(raw))) throw new NumberFormatException();
            } catch (NumberFormatException ex) { throw new ServiceException("照片对应的订单编号无效或重复", 400); }
        }
        if (orders.size() > 30 || ("SINGLE".equals(mode) && (orders.size() != 1 || !orders.contains(entry)))) {
            throw new ServiceException("单图号照片须关联当前订单，每张多图号照片最多关联 30 张订单", 400);
        }
        return new PrintingPhotoMark(type, mode, operation(batch), new ArrayList<>(orders));
    }

    static String operation(String input) {
        if (input == null || !input.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw new ServiceException("照片操作编号或上传批次无效", 400);
        }
        return input.toLowerCase(Locale.ROOT);
    }
}
