package com.forgeflow.mes.order;

import java.util.*;
import com.forgeflow.mes.order.quality.QualityArtwork;
import org.springframework.jdbc.core.JdbcTemplate;
import com.forgeflow.mes.order.execution.SampleService;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotRules.*;

/** Snapshot under the existing order flow lock. No parent remainder is counted twice. */
final class RouteLotOrder {
    final JdbcTemplate db;
    final RouteLotRules access;
    final long id,version,revision,required,user=actor();
    final boolean sample;
    final Map<String,Object> order,spec;
    final List<Map<String,Object>> steps,lots,issues;
    final Map<String,Object> current;
    final Map<Long,Map<String,Object>> stages=new LinkedHashMap<>();
    final Map<Long,Map<String,Object>> balances=new LinkedHashMap<>();
    final List<Long> restartTargets=new ArrayList<>();
    final List<Long> makeupTargets=new ArrayList<>();
    private final List<Map<String,Object>> restartSources=new ArrayList<>();
    final String restartReason;

    private final RouteLotSnapshot snapshot;

    RouteLotOrder(JdbcTemplate db,RouteLotRules access,long id,boolean lock) {
        this(db,access,id,RouteLotSnapshot.one(db,access,id,lock));
    }

    RouteLotOrder(JdbcTemplate db,RouteLotRules access,long id,RouteLotSnapshot snapshot) {
        this.id=id;
        this.access=access;
        this.db=db;
        this.snapshot=snapshot;
        order=snapshot.order;
        spec=snapshot.spec;
        version=number(order.get("version"));
        revision=number(order.get("revision"));
        required=number(order.get("requiredQty"));
        sample="SAMPLE".equals(order.get("phase"));
        steps=snapshot.steps;
        for(Map<String,Object> s:steps) stages.put(number(s.get("stageId")),s);
        current=stages.get(order.get("currentStage"));
        lots=snapshot.lots;
        for(Map<String,Object> l:lots) balances.put(number(l.get("lotId")),l);
        issues=snapshot.issues;
        issues.removeIf(i->!balances.containsKey(number(i.get("lotId"))));
        restartReason=access.chief && !sample?restartOptions():null;
        if(canPlanMakeup()) makeupOptions();
    }

    private String restartOptions() {
        Map<Long,Long> sources=new HashMap<>();
        for(Map<String,Object> l:lots) if(state(l,"PASS"))
            sources.merge(number(l.get("stageId")),qty(l),Long::sum);
        for(Map<String,Object> s:steps) {
            long key=number(s.get("stageId"));
            if(sources.containsKey(key)) restartSources.add(map("stageId",key,"quantity",sources.get(key)));
        }
        if(sources.isEmpty()) return "暂无可整单退回的合格批次";
        if(!issues.isEmpty() || lots.stream().anyMatch(l->!state(l,"PASS","LOSS") || l.get("pausedAt")!=null))
            return "请主管先核对暂停、在途及未结批次，处理完成后再整单退回";
        if(sources.size()!=restartSources.size() || sources.keySet().stream().anyMatch(k->!active(stages.get(k))))
            return "请主管先核对全部来源工序是否启用及变更审批状态";
        if(total("PASS")>Integer.MAX_VALUE) return "请主管核实实际返工数";
        Map<String,Object> first=stage(restartSources.get(0));
        for(Map<String,Object> s:steps) {
            if(active(s) && INSPECT.contains(code(s)) && !EXTERNAL.contains(code(s))) restartTargets.add(number(s.get("stageId")));
            if(s==first) break;
        }
        if(restartTargets.isEmpty()) return "各批次尚无共同可退的厂内专检工序，请主管核对原路线和加工方";
        return "最早合格批在"+first.get("name")+"，只能退回所有合格批均已到达的厂内专检工序";
    }
    static String code(Map<String,Object> s) {return s==null?"":String.valueOf(s.get("code"));}
    static boolean state(Map<String,Object> lot,String... values) {return Arrays.asList(values).contains(lot.get("state"));}
    static long qty(Map<String,Object> lot) {return number(lot.get("quantity"));}
    Map<String,Object> stage(Map<String,Object> l) {return stages.get(l.get("stageId"));}
    Map<String,Object> next(Map<String,Object> s) {
        if(s==null) return null;
        for(Map<String,Object> n:steps)
            if(number(n.get("seq"))>number(s.get("seq")) && !Arrays.asList("FORGEFLOW-N008","FORGEFLOW-N016").contains(code(n))) return n;
        return null;
    }
    Map<String,Object> find(String key) {return steps.stream().filter(s->key.equals(code(s))).findFirst().orElse(null);}
    Map<String,Object> issue(Map<String,Object> l,String kind) {
        return issues.stream().filter(i->i.get("lotId").equals(l.get("lotId")) && kind.equals(i.get("kind"))).findFirst().orElse(null);
    }
    /** The first coloring handover has no upstream PASS balance to restore. */
    final class FirstReceipt {
        final List<Map<String,Object>> working=new ArrayList<>();
        final long planned,received,minimum;
        Map<String,Object> difference;
        boolean pending;
        FirstReceipt(Map<String,Object> lot) {
            planned=number(lot.get("sourceQty"));
            for(Map<String,Object> row:lots) if(Objects.equals(lot.get("parentId"),row.get("parentId"))) {
                if(issue(row,"CORRECT")!=null) pending=true;
                if(state(row,"DIFFERENCE")) difference=row;
                if(state(row,"WORKING") && row.get("pausedAt")==null && Objects.equals(row.get("ownerId"),lot.get("ownerId")))
                    working.add(row);
            }
            received=planned-(difference==null?0:qty(difference));
            minimum=Math.max(1,received-working.stream().mapToLong(RouteLotOrder::qty).sum());
        }
        String reason() {
            if(pending) return "实收更正待另一名主管审核，请先核对申请，不能重复更正或补收";
            return "首站派单 "+planned+" 件，已收 "+received+" 件。实物到齐请补收，误录请申请更正为 "+
                minimum+" 至 "+planned+" 件，已处理或暂停的件数不可下调";
        }
        void validate(long quantity) {
            if(quantity<minimum || quantity>planned)
                throw conflict("本次实收只能更正为 "+minimum+" 至 "+planned+" 件，请核实已处理或暂停的批次");
        }
        void describe(Map<String,Object> row) {
            row.put("firstReceipt",true);
            row.put("receivedQuantity",received);
            row.put("correctionMin",minimum);
            row.put("correctionMax",planned);
            row.put("correctionReason",reason());
        }
    }
    FirstReceipt firstReceipt(Map<String,Object> l) {
        return l!=null && COLOR.equals(code(l)) && l.get("directReceipt")!=null && number(l.get("directReceipt"))==1
            ?new FirstReceipt(l):null;
    }
    private boolean enabled(Map<String,Object> s) {
        if(s==null || (sample && number(s.get("seq"))<number(order.get("firstProduction"))) || !"Y".equals(s.get("enabled"))) return false;
        return state(order,"ACTIVE") || state(order,"CHANGE_PENDING") && order.get("cut")!=null && number(s.get("seq"))<number(order.get("cut"));
    }
    boolean active(Map<String,Object> s) {return "ACTIVE".equals(order.get("flowStatus")) && enabled(s);}
    boolean sampleHold(Map<String,Object> s) {
        return sample && s==current && enabled(s) && "ON_HOLD".equals(order.get("flowStatus")) && "SAMPLE_HOLD".equals(s.get("status"));
    }
    boolean samplePaused() {return sample && lots.stream().anyMatch(l->l.get("pausedAt")!=null);}
    long total(String... states) {return lots.stream().filter(l->state(l,states)).mapToLong(RouteLotOrder::qty).sum();}
    long checked(Map<String,Object> stage) {
        return lots.stream().filter(l->!state(l,"LOSS","DIFFERENCE","MAKEUP") &&
            (number(stage(l).get("seq"))>number(stage.get("seq")) || stage(l)==stage && state(l,"PASS","PACKED")))
            .mapToLong(RouteLotOrder::qty).sum();
    }
    boolean incomplete(Map<String,Object> stage) {
        return lots.stream().anyMatch(l->(stage(l)==stage && !state(l,"PASS","LOSS","PACKED") ||
            stage.get("stageId").equals(l.get("sourceId")) && state(l,"PROVISIONAL")));
    }
    boolean shortage() {
        return !sample && !lots.isEmpty() && total("PASS")<required && lots.stream().allMatch(l->state(l,"PASS","LOSS"));
    }
    private boolean canPlanMakeup() {return shortage() && lots.stream().anyMatch(l->access.manage(code(l)));}
    private void makeupOptions() {
        boolean hasBlankStage=find(STAMP)!=null || find(ALLOY)!=null;
        boolean printed=find(PRINT)!=null;
        boolean passed=total("PASS")>0;
        long earliest=lots.stream().filter(l->!passed || state(l,"PASS"))
            .mapToLong(l->number(stage(l).get("seq"))).min().orElse(0);
        for(Map<String,Object> step:steps) {
            if(!active(step) || number(step.get("seq"))>earliest) continue;
            String c=code(step);
            boolean colorStart=COLOR.equals(c) && active(next(step)) && COLOR_QC.equals(code(next(step)));
            if(hasBlankStage ? STAMP.equals(c) || ALLOY.equals(c) : printed && (colorStart || sendStep(step)))
                makeupTargets.add(number(step.get("stageId")));
        }
    }
    boolean sendStep(Map<String,Object> step) {
        Map<String,Object> destination=next(step);
        return active(destination) && (("FORGEFLOW-N008".equals(code(step)) && PLATE.equals(code(destination)) && spec.get("platingFactory")!=null)
            || ("FORGEFLOW-N016".equals(code(step)) && PRINT.equals(code(destination)) && spec.get("printOperator")!=null));
    }
    String makeupReason() {
        return makeupTargets.isEmpty()?"原路线没有可用的补件起点，请生产主管在生产路线核对补件来源、加工方和启用工序，补足前不能放行":
            "请主管按实际补件来源选择原路线起点，补件须逐站复检，补足前不能放行";
    }
    boolean mayReceive(String code) {
        return COLOR.equals(code)?access.assign || access.produce(code,order):access.inspect(code,order);
    }
    private Long owner;
    private boolean ownerLoaded;
    Long colorOwner() {
        if(snapshot.preloaded) return snapshot.owner;
        Map<String,Object> color=find(COLOR);
        if(!ownerLoaded && color!=null) {
            List<Long> ids=db.queryForList("SELECT JSON_UNQUOTE(JSON_EXTRACT(request_json,'$.ownerId')) FROM mes_route_movement "+
                "WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND phase=? AND action='ASSIGN' ORDER BY id DESC LIMIT 1",
                Long.class,id,color.get("stageId"),color.get("attemptNo"),order.get("phase"));
            owner=ids.isEmpty()?null:ids.get(0);
            ownerLoaded=true;
        }
        return owner;
    }
    boolean assignedToMe() {return Objects.equals(user,colorOwner());}
    private Map<String,Object> instructions() {
        Map<String,Object> data=map("craft",spec.get("craft"),"confirmation",spec.get("confirmation"));
        if(!access.chief && !mayReadArt() && steps.stream().noneMatch(s->access.manage(code(s)))) return data;
        Map<String,Object> sheet=snapshot.sheet!=null?snapshot.sheet:db.queryForMap("SELECT "+RouteLotSnapshot.SHEET+
            "FROM pro_workorder w WHERE w.workorder_id=?",id);
        data.put("notes",sheet.get("notes"));
        if(find(COLOR)!=null && (access.assign || assignedToMe() || access.manage(COLOR) || access.scoped(COLOR_QC,order))) {
            data.put("colorNote",spec.get("colorNote"));
            if(colorOwner()!=null) data.put("colorOwner",db.queryForObject("SELECT nick_name FROM sys_user WHERE user_id=?",String.class,colorOwner()));
        }
        if(find(PRINT)!=null && access.scoped(PRINT,order))
            for(String key:Arrays.asList("printOperator","printMethod","printColorNote")) data.put(key,spec.get(key));
        if(find(PLATE)!=null && access.scoped(PLATE,order)) {
            data.put("platingFactory",spec.get("platingFactory"));
            data.put("platingColor",sheet.get("platingColor"));
        }
        if(access.scoped(PACK,order))
            for(String key:Arrays.asList("accessoryRequirements","packagingRequirements")) data.put(key,sheet.get(key));
        return data;
    }
    List<String> startActions() {
        if(!active(current) || !"WAIT_RECEIVE".equals(current.get("status")) || !lots.isEmpty()) return Collections.emptyList();
        String c=code(current);
        if(access.produce(c,order)) {
            if(STAMP.equals(c)) return Collections.singletonList("CLAIM");
            if(ALLOY.equals(c)) return Collections.singletonList("SEND");
        }
        if(COLOR.equals(c) && access.assign) return Collections.singletonList("ASSIGN");
        if(("FORGEFLOW-N008".equals(c)||"FORGEFLOW-N016".equals(c)) && access.inspect(code(next(current)),order))
            return Collections.singletonList("SEND");
        return Collections.emptyList();
    }

    private boolean sampleReady(Map<String,Object> s,Map<String,Object> target) {
        if(!sample) return true;
        if(samplePaused() || PACK.equals(code(target)) || checked(s)!=required || incomplete(s)) return false;
        if(!"STAGED".equals(spec.get("confirmation")) || !Arrays.asList(COLOR_QC,PRINT).contains(code(s))) return true;
        return sampleReleased(s);
    }
    boolean sampleReleased(Map<String,Object> s) {
        if(!sample) return false;
        if(snapshot.preloaded) return snapshot.released.contains(number(s.get("stageId")));
        return db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_sample_checkpoint WHERE workorder_id=? AND stage_id=? "+
            "AND attempt_no=? AND sample_round=? AND artwork_id=? AND status='RELEASED' AND released_by IS NOT NULL)",
            Boolean.class,id,s.get("stageId"),s.get("attemptNo"),order.get("sampleRound"),order.get("artworkId"));
    }

    static boolean ownStampWork(Map<String,Object> lot,long user) {
        if(!STAMP.equals(code(lot)) || !state(lot,"WAIT_CHECK")) return false;
        Object source=lot.get("sourceState");
        if("REPAIRING".equals(source)) return number(lot.get("actor"))==user || Boolean.TRUE.equals(lot.get("ownStampRepair"));
        return ("WORKING".equals(source) || "PROVISIONAL".equals(source)) && lot.get("sourceOwner") instanceof Number
            && number(lot.get("sourceOwner"))==user;
    }

    List<String> actions(Map<String,Object> l) {
        List<String> out=new ArrayList<>();
        Map<String,Object> s=stage(l),target=next(s);
        String c=code(s),src=(String)l.get("sourceCode");
        boolean manager=access.manage(c), maker=access.produce(c,order), qc=access.inspect(c,order);
        boolean own=Objects.equals(l.get("ownerId"),user), sent=Objects.equals(l.get("actor"),user);
        if(state(l,"PACKED") || !(active(s) || l.get("pausedAt")!=null && sampleHold(s))) return out;
        if(state(l,"LOSS")) {
            if(manager && !makeupTargets.isEmpty() && total("PASS")==0) out.add("MAKEUP");
            return out;
        }
        if(l.get("pausedAt")!=null) {
            if(Objects.equals(l.get("pausedBy"),user) || manager) out.add("RESUME");
            return out;
        }
        if(state(l,"WORKING")) {
            if(maker && own && (!COLOR.equals(c) || assignedToMe())) {
                FirstReceipt receipt=firstReceipt(l);
                if(receipt==null || !receipt.pending) out.add("REPORT");
                if(receipt!=null && !receipt.pending && receipt.difference==null && receipt.minimum<receipt.planned) out.add("CORRECT");
            }
            if(STAMP.equals(c) && mayReceive(code(target)) && active(target)) out.add("PROVISIONAL");
        }
        if(state(l,"MAKEUP")) {
            if(COLOR.equals(c) && access.assign) out.add("ASSIGN");
            if(STAMP.equals(c) && maker) out.add("CLAIM");
            if(ALLOY.equals(c) && maker || sendStep(s) && access.inspect(code(target),order)) out.add("SEND");
        }
        if(state(l,"PROVISIONAL") && (Objects.equals(l.get("sourceOwner"),user) && access.produce(src,order) || access.manage(src)))
            out.add("BACKFILL");
        if(state(l,"HANDOVER","OUTSIDE")) {
            if(COLOR.equals(c)) {
                if(access.assign) out.add("ASSIGN");
                if(maker && assignedToMe()) out.add("RECEIVE");
            } else if(qc) out.add("RECEIVE");
        }
        boolean intact=qty(l)==number(l.get("initialQty"));
        if(intact && (state(l,"HANDOVER","OUTSIDE") && "PASS".equals(l.get("sourceState")) ||
            state(l,"WAIT_CHECK") && "WORKING".equals(l.get("sourceState"))) &&
            (sent && access.scoped(src,order) || access.manage(src))) out.add("WITHDRAW");
        if(state(l,"WAIT_CHECK") && qc && !ownStampWork(l,user)) out.add("CHECK");
        if(state(l,"DEFECT") && issue(l,"DISPUTE")==null && qc) out.add("DISPOSE");
        if(state(l,"REPAIRING") && (maker && (!COLOR.equals(c) || assignedToMe()) ||
                qc && !STAMP.equals(c))) out.add("REPAIR");
        if(state(l,"PASS")) {
            if(qc && !PACK.equals(c) && active(target) && issue(l,"PARTIAL")==null && sampleReady(s,target)) {
                if(!incomplete(s) || issue(l,"APPROVED")!=null) out.add("RELEASE");
                else if(!sample) out.add("PARTIAL");
            }
            if(qc && !samplePaused() && !incomplete(s) && lots.stream().filter(x->stage(x)==s && state(x,"PASS")).count()>1) out.add("MERGE");
            if(manager && !makeupTargets.isEmpty()) out.add("MAKEUP");
            if(!restartTargets.isEmpty()) out.add("RESTART");
        }
        if(state(l,"DIFFERENCE") && issue(l,"CORRECT")==null) {
            if(COLOR.equals(c)?maker && assignedToMe():mayReceive(c)) out.add("SUPPLY");
            if((COLOR.equals(c)?maker && assignedToMe():mayReceive(c)) || access.inspect(src,order)) out.add("CORRECT");
        }
        if(manager || own && access.scoped(c,order) || qc && state(l,"WAIT_CHECK")) out.add("PAUSE");
        return out;
    }
    List<String> decisions(Map<String,Object> i) {
        Map<String,Object> l=balances.get(i.get("lotId"));
        if(!active(stage(l)) || l.get("pausedAt")!=null) return Collections.emptyList();
        if("DIFFERENCE".equals(i.get("kind"))) return intersect(actions(l),"SUPPLY","CORRECT");
        if(!access.manage(code(l)) || Objects.equals(i.get("actor"),user)) return Collections.emptyList();
        if(Arrays.asList("PARTIAL","CORRECT").contains(i.get("kind"))) return Arrays.asList("APPROVE","REJECT");
        if("DISPUTE".equals(i.get("kind"))) return Collections.singletonList("JUDGE");
        return Collections.emptyList();
    }
    private List<String> intersect(List<String> actions,String... choices) {
        List<String> result=new ArrayList<>(Arrays.asList(choices)); result.retainAll(actions); return result;
    }

    List<Map<String,Object>> colorUsers() {
        if(access.colorUsers==null) access.colorUsers=db.queryForList("SELECT DISTINCT u.user_id userId,u.nick_name name FROM sys_user u "+
            "JOIN sys_user_role ur USING(user_id) JOIN sys_role r USING(role_id) JOIN sys_role_menu rm USING(role_id) "+
            "JOIN sys_menu m ON m.menu_id=rm.menu_id JOIN badge_user_department d ON d.user_id=u.user_id "+
            "JOIN md_workshop w ON w.workshop_id=d.workshop_id WHERE u.status='0' AND u.del_flag='0' AND r.status='0' "+
            "AND r.del_flag='0' AND m.status='0' AND m.perms='mes:coloring:work' AND w.workshop_code='FORGEFLOW-N011' "+
            "AND w.enable_flag='Y' ORDER BY u.user_id");
        return access.colorUsers;
    }

    boolean mayReadArt() {
        return steps.stream().anyMatch(s->access.produce(code(s),order) && (!COLOR.equals(code(s)) || assignedToMe()) || access.inspect(code(s),order))
            || access.assign && find(COLOR)!=null;
    }

    String reason(Map<String,Object> l) {
        if(l!=null && state(l,"PACKED")) return "终检已放行，实际装箱件数请按当前箱单核对";
        String flow=Objects.toString(order.get("flowStatus"),"");
        if("CLOSED".equals(flow)) return "工单已关单，仅可查看历史记录";
        if("CANCELED".equals(flow) || state(order,"CANCELED")) return "工单已取消，不能继续生产";
        if("SHIPPED".equals(flow)) return "工单已发货，等待业务员核实客户收货及质量情况";
        if("WAIT_CLOSE".equals(flow)) return "生产流程已完成，等待关单";
        if(samplePaused()) return SampleService.PAUSE_MESSAGE;
        if(!"ACTIVE".equals(flow)) {
            if(current!=null && "SAMPLE_HOLD".equals(current.get("status"))) return "样品待业务员转达确认，再由开单员放行";
            if("ON_HOLD".equals(flow)) return "工单已暂停，请联系主管核对处理进度";
            return "工单尚未进入生产，请核对当前流程状态";
        }
        if(l==null) return "请核对工序，等待前序交接或由指定岗位办理";
        if(l.get("pausedAt")!=null) return "已暂停，由暂停人或主管恢复";
        if(ownStampWork(l,user)) return "本人制胚或返修的批次不能自检，请另一名有本工序专检权限的人员清点并检验。";
        if(state(l,"WAIT_CHECK")) return "请由本工序专检清点并检验";
        if(state(l,"PASS") && PACK.equals(code(l))) return "请包装品检核对足数后上传最终成品照";
        if(state(l,"PASS") && incomplete(stage(l))) return "仍有待检或返工件，请专检核对或申请分批放行";
        if(state(l,"PROVISIONAL")) return "实物已暂收，请原生产人或主管补报，完成专检后交接";
        if(state(l,"DIFFERENCE")) return "实收有差异，请双方核对后补收或申请更正";
        if(state(l,"OUTSIDE")) return "在外加工，请回厂专检登记本次实收";
        if(state(l,"LOSS")) return "已登记损耗";
        return "请由对应岗位核对本批最新状态与负责人";
    }
    Map<String,Object> view(boolean inbox) {
        Map<String,Object> result=new LinkedHashMap<>(order);
        for(String key:Arrays.asList("mouldUserId","artworkId","currentStage","cut","requiredQty","firstProduction")) result.remove(key);
        result.put("required",required);
        if(canPlanMakeup()) {
            result.put("makeupTargetStageIds",makeupTargets);
            result.put("makeupReason",makeupReason());
        }
        if(samplePaused()) result.put("samplePauseReason",SampleService.PAUSE_MESSAGE);
        if(restartReason!=null) {
            result.put("restartQuantity",total("PASS"));
            result.put("restartSources",restartSources);
            result.put("restartTargetStageIds",restartTargets);
            result.put("restartReason",restartReason);
        }
        if(!inbox) result.put("instructions",instructions());
        result.put("artworkUrl",mayReadArt()?"/mes/routes/orders/"+id+"/lots/artwork":null);
        result.put("steps",steps);
        List<String> starts=startActions();
        result.put("actions",starts);
        if(!inbox && starts.contains("CLAIM")) result.put("mouldCount",spec.get("mouldCount"));
        if(current!=null) for(String key:Arrays.asList("stageId","attemptNo","code","name")) result.put(key,current.get(key));
        boolean todo=!starts.isEmpty();
        List<Map<String,Object>> display=new ArrayList<>(),problems=new ArrayList<>();
        for(Map<String,Object> l:lots) {
            Map<String,Object> row=new LinkedHashMap<>(l);
            row.remove("directReceipt");
            List<String> a=actions(l);
            boolean local=access.scoped(code(l),order);
            if(COLOR.equals(code(l)) && !access.assign && !access.manage(COLOR) && !assignedToMe()) local=false;
            boolean involved=local || !a.isEmpty() || access.scoped((String)l.get("sourceCode"),order);
            if(!local && COLOR.equals(code(l)) && access.produce(COLOR,order)) involved=true;
            if(!involved) continue;
            FirstReceipt receipt=local?firstReceipt(l):null;
            if(receipt!=null) receipt.describe(row);
            for(String key:Arrays.asList("actor","sourceOwner","ownStampRepair","pausedBy","checkId")) row.remove(key);
            if(inbox || !local || !PRINT.equals(code(l))) row.remove("actorName");
            if(!local) for(String key:Arrays.asList("ownerId","ownerName","photoId","supplier","pauseReason")) row.remove(key);
            if(!access.inspect(code(l),order)) row.remove("photoId");
            row.put("actions",a);
            row.put("canRead",local || !a.isEmpty());
            row.put("batchNo","B"+l.get("lotId"));
            row.put("reason",!local && COLOR.equals(code(l)) && access.produce(COLOR,order)?
                "本单未派给你，请上色主管核对派单":reason(l));
            if(state(l,"PASS") && (a.contains("RELEASE") || access.manage(code(l))) && EXTERNAL.contains(code(next(stage(l)))))
                row.put("destination",spec.get(PLATE.equals(code(next(stage(l))) )?"platingFactory":"printOperator"));
            if(a.stream().anyMatch(x->!Arrays.asList("PAUSE","WITHDRAW","RESTART").contains(x))) todo=true;
            display.add(row);
        }
        if(!inbox)QualityArtwork.attachLots(db,display);
        for(Map<String,Object> i:issues) {
            Map<String,Object> l=balances.get(i.get("lotId"));
            if(!access.scoped(code(l),order) && !access.scoped((String)l.get("sourceCode"),order)) continue;
            if((COLOR.equals(code(l)) || COLOR.equals(l.get("sourceCode"))) && access.produce(COLOR,order) &&
                !access.assign && !access.manage(COLOR) && !assignedToMe()) continue;
            Map<String,Object> row=new LinkedHashMap<>(i);
            FirstReceipt receipt=firstReceipt(l);
            if(receipt!=null) receipt.describe(row);
            row.remove("actor");
            row.put("stageId",l.get("stageId"));row.put("attemptNo",l.get("attemptNo"));
            row.put("actions",decisions(i));
            if(!decisions(i).isEmpty()) todo=true;
            problems.add(row);
        }
        if(inbox && !todo) return null;
        if(access.assign && find(COLOR)!=null) result.put("colorUsers",colorUsers());
        result.put("lots",display);
        result.put("issues",problems);
        result.put("reason",reason(null));
        long planned=snapshot.planned!=null?snapshot.planned:db.queryForObject(RouteLotSnapshot.PLANNED+
            "AND m.workorder_id=? AND m.phase=?",Long.class,id,order.get("phase"));
        long produced=lots.stream().filter(l->!state(l,"MAKEUP","PROVISIONAL") && !(state(l,"WORKING") && STAMP.equals(code(l))) &&
            !(state(l,"OUTSIDE") && ALLOY.equals(code(l)) && number(l.get("roundNo"))==1)).mapToLong(RouteLotOrder::qty).sum();
        long good=total("PASS","PACKED");
        result.put("totals",map("planned",planned,"produced",produced,"qualified",good,"loss",total("LOSS"),
            "spare",sample?0:Math.max(0,checked(find(PACK))-required),"open",issues.size(),"shortage",shortage()?required-good:0));
        return result;
    }
}
