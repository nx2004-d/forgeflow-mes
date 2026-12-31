package com.forgeflow.mes.order;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

final class WorkshopAlertTime {
    private WorkshopAlertTime() {}
    static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    static String at(String column) {
        return "DATE_FORMAT("+WorkshopTime.local(column)+",'%Y-%m-%d %H:%i:%s')";
    }
    static LocalDateTime parse(Object value) {
        return value==null?null:LocalDateTime.parse(value.toString(),DATE);
    }
    static long seconds(LocalDateTime start,LocalDateTime end) {
        return start==null || end==null?0:Math.max(0,Duration.between(start,end).getSeconds());
    }

    // Count the union of pauses, clipped to this activity, including an open interval.
    static long pausedSeconds(LocalDateTime start,LocalDateTime end,List<LocalDateTime[]> intervals) {
        long total=0;
        LocalDateTime cursor=start;
        List<LocalDateTime[]> ordered=new ArrayList<>(intervals);
        ordered.sort(Comparator.comparing(a->a[0]));
        for(LocalDateTime[] interval:ordered) {
            if(!cursor.isBefore(end)) break;
            LocalDateTime from=interval[0].isAfter(cursor)?interval[0]:cursor;
            LocalDateTime until=interval[1]==null || interval[1].isAfter(end)?end:interval[1];
            if(from.isBefore(until)) {
                total+=seconds(from,until);
                cursor=until;
            }
        }
        return total;
    }

    static int level(long elapsed,LocalDateTime now,LocalDateTime due,int[] limits) {
        if(due!=null) {
            if(now.isBefore(due)) return 0;
            if(limits==null) return 1;
            elapsed=seconds(due,now)+60L*limits[0];
        }
        if(limits!=null) for(int i=2;i>=0;i--) if(elapsed>=60L*limits[i]) return i+1;
        return 0;
    }

    static String risk(LocalDate today,LocalDate requested) {
        return requested==null || requested.isAfter(today)?"":requested.equals(today)?"TODAY":"OVERDUE";
    }
}
