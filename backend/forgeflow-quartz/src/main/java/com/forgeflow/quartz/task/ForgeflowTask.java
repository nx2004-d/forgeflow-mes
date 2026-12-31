package com.forgeflow.quartz.task;

import org.springframework.stereotype.Component;
import com.forgeflow.common.utils.StringUtils;

/**
 * 定时任务调度测试
 * 
 * @author ForgeFlow contributors
 */
@Component("forgeflowTask")
public class ForgeflowTask
{
    public void forgeflowMultipleParams(String s, Boolean b, Long l, Double d, Integer i)
    {
        System.out.println(StringUtils.format("执行多参方法： 字符串类型{}，布尔类型{}，长整型{}，浮点型{}，整形{}", s, b, l, d, i));
    }

    public void forgeflowParams(String params)
    {
        System.out.println("执行有参方法：" + params);
    }

    public void forgeflowNoParams()
    {
        System.out.println("执行无参方法");
    }
}
