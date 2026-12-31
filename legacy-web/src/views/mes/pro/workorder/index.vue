<template>
  <div class="app-container">
    <el-form :model="queryParams" ref="queryForm" size="small" :inline="true" v-show="showSearch" label-width="68px">
      <el-form-item label="订单编号" prop="workorderCode">
        <el-input
          v-model="queryParams.workorderCode"
          placeholder="请输入订单编号"
          clearable
          @keyup.enter.native="handleQuery"
        />
      </el-form-item>
      <el-form-item label="订单内容" prop="workorderName">
        <el-input
          v-model="queryParams.workorderName"
          placeholder="请输入订单名称或内容"
          clearable
          @keyup.enter.native="handleQuery"
        />
      </el-form-item>

      <el-form-item label="客户名称" prop="clientName">
        <el-input
          v-model="queryParams.clientName"
          placeholder="请输入客户名称"
          clearable
          @keyup.enter.native="handleQuery"
        />
      </el-form-item>
      <el-form-item label="交期" prop="requestDate">
        <el-date-picker clearable
                        v-model="queryParams.requestDate"
                        type="date"
                        value-format="yyyy-MM-dd"
                        placeholder="请选择交期">
        </el-date-picker>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" icon="el-icon-search" size="mini" @click="handleQuery">搜索</el-button>
        <el-button icon="el-icon-refresh" size="mini" @click="resetQuery">重置</el-button>
      </el-form-item>
    </el-form>

    <el-row :gutter="10" class="mb8">
      <el-col :span="1.5">
        <el-button
          type="primary"
          plain
          icon="el-icon-plus"
          size="mini"
          @click="handleAdd"
          v-hasPermi="['mes:pro:workorder:add']"
        >新增</el-button>
      </el-col>
      <el-col :span="1.5">
        <el-button
          type="warning"
          plain
          icon="el-icon-download"
          size="mini"
          @click="handleExport"
          v-hasPermi="['mes:pro:workorder:export']"
        >导出</el-button>
      </el-col>
      <right-toolbar :showSearch.sync="showSearch" @queryTable="getList"></right-toolbar>
    </el-row>

    <el-table
      v-loading="loading"
      :data="workorderList"
      row-key="workorderId"
    >
      <el-table-column label="订单编号" width="180" prop="workorderCode" >
        <template slot-scope="scope">
          <el-button
            size="mini"
            type="text"
            @click="handleView(scope.row)"
            v-hasPermi="['mes:pro:workorder:query']"
          >{{scope.row.workorderCode}}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="订单内容" width="240" align="center" prop="workorderName" :show-overflow-tooltip="true"/>
      <el-table-column label="客户名称" align="center" prop="clientName" :show-overflow-tooltip="true"/>
      <el-table-column label="订单数量" align="center" prop="quantity" />
      <el-table-column label="已完成数量" align="center" width="100px" prop="quantityProduced" />
      <el-table-column label="交期" align="center" prop="requestDate" width="180">
        <template slot-scope="scope">
          <span>{{ parseTime(scope.row.requestDate, '{y}-{m}-{d}') }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" align="center" prop="status">
        <template slot-scope="scope">
          <dict-tag :options="dict.type.mes_order_status" :value="scope.row.status"/>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="340px" align="center" class-name="small-padding fixed-width">
        <template slot-scope="scope">
          <el-button
            size="mini"
            type="text"
            icon="el-icon-edit"
            v-if="canEditOrder(scope.row)"
            @click="handleUpdate(scope.row)"
            v-hasPermi="['mes:pro:workorder:edit']"
          >修改</el-button>
          <el-button
            size="mini"
            type="text"
            icon="el-icon-circle-check"
            v-if="scope.row.status =='CONFIRMED'"
            @click="handleFinish(scope.row)"
            v-hasPermi="['mes:pro:workorder:update']"
          >完成</el-button>
          <el-button
            size="mini"
            type="text"
            icon="el-icon-link"
            @click="handlePublicLink(scope.row)"
            v-hasPermi="['mes:pro:workorder:query']"
          >客户链接</el-button>
          <el-button
            size="mini"
            type="text"
            icon="el-icon-delete"
            v-if="canDeleteOrder(scope.row)"
            @click="handleDelete(scope.row)"
            v-hasPermi="['mes:pro:workorder:remove']"
          >删除</el-button>
        </template>
      </el-table-column>
    </el-table>
    <pagination
      v-show="total>0"
      :total="total"
      :page.sync="queryParams.pageNum"
      :limit.sync="queryParams.pageSize"
      @pagination="getList"
    />

    <!-- 添加或修改订单对话框 -->
    <el-dialog :title="title" :visible.sync="open" width="960px" @close="cancel" append-to-body>
      <el-form ref="form" :model="form" :rules="rules" label-width="100px">
        <el-row>
          <el-col :span="24">
            <el-row>
              <el-col :span="16">
                <el-form-item label="订单编号" prop="workorderCode">
                  <el-input v-model="form.workorderCode" placeholder="请输入订单编号" />
                </el-form-item>
              </el-col>
              <el-col :span="8">
                <el-form-item  label-width="80">
                  <el-switch v-model="autoGenFlag"
                             active-color="#13ce66"
                             active-text="自动生成"
                             @change="handleAutoGenChange(autoGenFlag)" v-if="optType != 'view' && form.status =='PREPARE'">
                  </el-switch>
                </el-form-item>
              </el-col>
            </el-row>
            <el-row>
              <el-col :span="24">
                <el-form-item label="订单内容" prop="workorderName">
                  <el-input v-model="form.workorderName" placeholder="例如：Hard Enamel Pins / 50mm / gold plating" />
                </el-form-item>
              </el-col>
            </el-row>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="24">
            <el-form-item label="客户" prop="clientName">
              <el-input v-model="form.clientName" readonly placeholder="请选择客户" >
                <el-button slot="append" @click="handleSelectClient" icon="el-icon-search"></el-button>
              </el-input>
              <ClientSelect ref="clientSelect" @onSelected="onClientSelected" > </ClientSelect>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="8">
            <el-form-item label="订单数量" prop="quantity">
              <el-input-number :min="1" :max="99999999" v-model="form.quantity" placeholder="请输入订单数量" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="交期" prop="requestDate">
              <el-date-picker clearable
                              v-model="form.requestDate"
                              type="date"
                              value-format="yyyy-MM-dd"
                              placeholder="请选择交期">
              </el-date-picker>
            </el-form-item>
          </el-col>
          <el-col :span="8">
          </el-col>
        </el-row>
        <el-row>
          <el-col></el-col>
          <el-col></el-col>
          <el-col></el-col>
        </el-row>
        <el-row>
          <el-col :span="24">
            <el-form-item label="备注" prop="remark">
              <el-input v-model="form.remark" type="textarea" placeholder="请输入内容" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <div slot="footer" class="dialog-footer">
        <el-button type="primary" @click="submitForm" v-if="canSaveOrder(form) && optType !='view' ">保 存</el-button>
        <el-button type="success" @click="handleConfirm" v-if="form.status =='PREPARE' && optType !='view'  && form.workorderId !=null">确 认</el-button>
        <el-button @click="cancel">关 闭</el-button>
      </div>
    </el-dialog>

    <el-dialog title="客户进度链接" :visible.sync="publicLinkOpen" width="760px" append-to-body>
      <el-alert
        title="这个链接是给客户看的公开进度页，只展示订单进度，不展示后台权限、上传人和内部备注。"
        type="info"
        :closable="false"
        show-icon
        class="mb16"
      />
      <el-form label-width="110px" size="small">
        <el-form-item label="订单编号">
          <el-input v-model="publicLinkOrderNo" readonly />
        </el-form-item>
        <el-form-item label="公开链接">
          <el-input v-model="publicLink.publicUrl" readonly />
          <el-button
            class="mt8"
            size="mini"
            icon="el-icon-document-copy"
            v-clipboard:copy="publicLink.publicUrl"
            v-clipboard:success="clipboardSuccess"
          >复制链接</el-button>
          <el-button
            class="mt8"
            size="mini"
            icon="el-icon-view"
            @click="openPublicLink"
          >打开预览</el-button>
        </el-form-item>
        <el-form-item label="GemPages代码">
          <el-input v-model="publicLink.iframeCode" type="textarea" :rows="4" readonly />
          <el-button
            class="mt8"
            size="mini"
            type="primary"
            plain
            icon="el-icon-document-copy"
            v-clipboard:copy="publicLink.iframeCode"
            v-clipboard:success="clipboardSuccess"
          >复制嵌入代码</el-button>
        </el-form-item>
      </el-form>
      <div slot="footer" class="dialog-footer">
        <el-button @click="publicLinkOpen = false">关 闭</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import { listWorkorder, getWorkorder, delWorkorder, addWorkorder, updateWorkorder ,dofinish} from "@/api/mes/pro/workorder";
import ClientSelect from "@/components/clientSelect/single.vue";
import {genCode} from "@/api/system/autocode/rule"
import { publishWorkorderLink } from "@/api/badge/public";

export default {
  name: "Workorder",
  dicts: ['mes_order_status'],
  components: {
    ClientSelect
  },
  data() {
    return {
      //自动生成编码
      autoGenFlag:false,
      optType: undefined,
      // 遮罩层
      loading: true,
      // 显示搜索条件
      showSearch: true,
      // 非单个禁用
      single: true,
      // 总条数
      total: 0,
      // 非多个禁用
      multiple: true,
      // 订单表格数据
      workorderList: [],
      // 弹出层标题
      title: "",
      // 是否显示弹出层
      open: false,
      publicLinkOpen: false,
      publicLinkOrderNo: "",
      publicLink: {},
      // 查询参数
      queryParams: {
        pageNum: 1,
        pageSize: 10,
        workorderCode: null,
        workorderName: null,
        orderSource: null,
        sourceCode: null,
        productId: null,
        productCode: null,
        productName: null,
        productSpc: null,
        unitOfMeasure: null,
        quantity: null,
        quantityProduced: null,
        quantityChanged: null,
        quantityScheduled: null,
        clientId: null,
        clientCode: null,
        clientName: null,
        requestDate: null,
        parentId: null,
        ancestors: null,
        status: null,
      },
      // 表单参数
      form: {},
      // 表单校验
      rules: {
        workorderCode: [
          { required: true, message: "订单编号不能为空", trigger: "blur" },
          { max: 64, message: "字段过长", trigger: "blur" }
        ],
        workorderName: [
          { required: true, message: "订单内容不能为空", trigger: "blur" },
          { max: 100, message: "字段过长", trigger: "blur" }
        ],
        clientName: [
          { required: true, message: "客户不能为空", trigger: "change" }
        ],
        quantity: [
          { required: true, message: "订单数量不能为空", trigger: "blur" }
        ],
        requestDate: [
          { required: true, message: "交期不能为空", trigger: "blur" }
        ],
        remark: [
          { max: 250, message: '长度必须小于250个字符', trigger: 'blur' }
        ]
      }
    };
  },
  created() {
    this.getList();
  },
  methods: {
    /** 查询订单列表 */
    getList() {
      this.loading = true;
      listWorkorder(this.queryParams).then(response => {
        this.workorderList = response.rows;
        this.total = response.total;
        this.loading = false;
      });
    },
    // 取消按钮
    cancel() {
      this.open = false;
      this.reset();
    },
    // 表单重置
    reset() {
      this.form = {
        workorderId: null,
        workorderCode: null,
        workorderName: null,
        workorderType: 'SELF',
        orderSource: 'ORDER',
        sourceCode: null,
        productId: 10022,
        productCode: 'CUSTOM-ORDER',
        productName: 'Custom Order',
        productSpc: null,
        unitOfMeasure: 'PCS',
        unitName: '个',
        quantity: null,
        quantityProduced: null,
        quantityChanged: null,
        quantityScheduled: null,
        clientId: null,
        clientCode: null,
        clientName: null,
        requestDate: null,
        parentId: 0,
        ancestors: "0",
        status: "PREPARE",
        remark: null,
        createBy: null,
        createTime: null,
        updateBy: null,
        updateTime: null
      };
      this.autoGenFlag = false;
      this.resetForm("form");
    },
    /** 搜索按钮操作 */
    handleQuery() {
      this.getList();
    },
    /** 重置按钮操作 */
    resetQuery() {
      this.resetForm("queryForm");
      this.handleQuery();
    },
    /** 新增按钮操作 */
    handleAdd(row) {
      this.reset();
      this.form.parentId = 0;
      this.form.ancestors = "0";
      this.open = true;
      this.title = "添加订单";
      this.optType="add";
    },
    // 查询明细按钮操作
    handleView(row){
      this.reset();
      const workorderId = row.workorderId || this.ids;
      getWorkorder(workorderId).then(response => {
        this.form = response.data
        this.open = true;
        this.title = "查看订单";
        this.optType = "view";
      });
    },
    /** 修改按钮操作 */
    handleUpdate(row) {
      this.reset();
      getWorkorder(row.workorderId).then(response => {
        this.form = response.data;

        this.form.workorderCode = response.data.workorderCode
        this.form.workorderId = response.data.workorderId
        this.open = true;
        this.title = "修改订单";
        this.optType="edit";
      });
    },
    /** 提交按钮 */
    submitForm() {
      this.form.orderSource = this.form.orderSource || 'ORDER';
      this.form.workorderType = this.form.workorderType || 'SELF';
      this.form.productId = this.form.productId || 10022;
      this.form.productCode = this.form.productCode || 'CUSTOM-ORDER';
      this.form.productName = this.form.productName || 'Custom Order';
      this.form.unitOfMeasure = this.form.unitOfMeasure || 'PCS';
      this.form.unitName = this.form.unitName || '个';
      this.form.parentId = 0;
      this.form.ancestors = "0";
      this.$refs["form"].validate(valid => {
        if (valid) {
          if (this.form.workorderId != null) {
            updateWorkorder(this.form).then(response => {
              this.$modal.msgSuccess("修改成功");
              this.getList();
            });
          } else {
            addWorkorder(this.form).then(response => {
              this.$modal.msgSuccess("新增成功");
              //this.open = false;
              this.form.workorderId = response.data;
              this.getList();
            });
          }
        }
      });
    },
    /** 删除按钮操作 */
    handleDelete(row) {
      this.$modal.confirm('是否确认删除订单编号为"' + row.workorderCode + '"？删除后会同步清理该订单的扫码进度和旧关联数据。').then(function() {
        return delWorkorder(row.workorderId);
      }).then(() => {
        this.getList();
        this.$modal.msgSuccess("删除成功");
      }).catch(() => {});
    },
    handleSelectClient(){
      this.$refs.clientSelect.showFlag = true;
    },
    /** 导出按钮操作 */
    handleExport() {
      this.download('mes/pro/workorder/export', {
        ...this.queryParams
      }, `workorder_${new Date().getTime()}.xlsx`)
    },
    handleConfirm(){
      let that = this;
      this.$modal.confirm('确认订单信息？确认后将进入进度跟踪流程。').then(function(){
        that.form.status = 'CONFIRMED';
        that.submitForm();
      });
    },
    handleFinish(row){
      const workorderIds = row.workorderId || this.ids;
      this.$modal.confirm('确认完成订单？完成后将无法继续扫码上传进度。').then(function() {
        return dofinish(workorderIds)
      }).then(() => {
        this.getList();
        this.$modal.msgSuccess("更改成功");
      }).catch(() => {});
    },
    canEditOrder(row) {
      return row && (row.status === 'PREPARE' || row.status === 'CONFIRMED');
    },
    canSaveOrder(row) {
      return row && (row.status === 'PREPARE' || row.status === 'CONFIRMED');
    },
    canDeleteOrder(row) {
      return !!row;
    },
    handlePublicLink(row) {
      this.publicLinkOrderNo = row.workorderCode;
      publishWorkorderLink(row.workorderId).then(response => {
        this.publicLink = response.data || {};
        this.publicLinkOpen = true;
      });
    },
    openPublicLink() {
      if (this.publicLink && this.publicLink.publicUrl) {
        window.open(this.publicLink.publicUrl, '_blank');
      }
    },
    clipboardSuccess() {
      this.$modal.msgSuccess("复制成功");
    },
    //客户选择弹出框
    onClientSelected(obj){
      if(obj != undefined && obj != null){
        this.form.clientId = obj.clientId;
        this.form.clientCode = obj.clientCode;
        this.form.clientName = obj.clientName;
      }
    },
    //自动生成编码
    handleAutoGenChange(autoGenFlag){
      if(autoGenFlag){
        genCode('WORKORDER_CODE').then(response =>{
          this.form.workorderCode = response;
        });
      }else{
        this.form.workorderCode = null;
      }
    }
  }
};
</script>

<style scoped>
.mb16 {
  margin-bottom: 16px;
}

.mt8 {
  margin-top: 8px;
}
</style>
