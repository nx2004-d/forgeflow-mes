package com.forgeflow.mes.staff;

import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.enums.BusinessType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/staff")
@PreAuthorize("isAuthenticated()")
public class StaffDirectoryController {
    private final StaffDirectoryService staff;
    public StaffDirectoryController(StaffDirectoryService staff){this.staff=staff;}

    @GetMapping("/catalog")
    public AjaxResult catalog(){return AjaxResult.success(staff.catalog());}

    @GetMapping("/employees")
    public AjaxResult employees(@RequestParam(required=false) String departmentCode,
                                @RequestParam(required=false) Long templateId,
                                @RequestParam(required=false) String keyword,
                                @RequestParam(required=false) String status,
                                @RequestParam(defaultValue="1") int pageNum,
                                @RequestParam(defaultValue="20") int pageSize,
                                @RequestParam(defaultValue="false") boolean advanced,
                                @RequestParam(required=false) String roleCategory,
                                @RequestParam(required=false) Long roleId) {
        return AjaxResult.success(staff.employees(departmentCode,templateId,keyword,status,pageNum,pageSize,advanced,roleCategory,roleId));
    }
    @GetMapping("/employees/{id}")
    public AjaxResult employee(@PathVariable Long id){return AjaxResult.success(staff.employeeDetail(id));}
    @PostMapping("/employees")
    @Log(title="员工新增",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult create(@RequestBody Map<String,Object> request){return AjaxResult.success(staff.saveEmployee(null,request));}
    @PutMapping("/employees/{id}")
    @Log(title="员工资料与授权更新",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult update(@PathVariable Long id,@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.saveEmployee(id,request));
    }
    @PostMapping("/employees/{id}/rename")
    @Log(title="员工登录账号修改",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult rename(@PathVariable Long id,@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.renameEmployee(id,request));
    }
    @PostMapping("/employees/{id}/reset-password")
    @Log(title="员工密码重置",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult resetPassword(@PathVariable Long id,@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.resetEmployeePassword(id,request));
    }
    @PostMapping("/departments")
    public AjaxResult createDepartment(@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.saveDepartment(null,request));
    }
    @PutMapping("/departments/{code}")
    public AjaxResult updateDepartment(@PathVariable String code,@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.saveDepartment(code,request));
    }
    @PostMapping("/templates")
    public AjaxResult createTemplate(@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.saveTemplate(null,request));
    }
    @PutMapping("/templates/{id}")
    public AjaxResult updateTemplate(@PathVariable Long id,@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.saveTemplate(id,request));
    }
    @PostMapping("/templates/{id}/preview")
    public AjaxResult preview(@PathVariable Long id,@RequestBody Map<String,Object> request){
        return AjaxResult.success(staff.preview(id,request));
    }
}
