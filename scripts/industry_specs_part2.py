#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""行业卡源数据 · 第 2 部分（GB/T 4754—2017 大类 34–68）。"""

SPECS = [
    dict(code="34", title="机床切削力与主轴功率校核",
         goal="按主轴功率与切削速度核算切削力，校验刀具与夹具刚性",
         sop=["确认工件材料、刀具材质与切削速度",
              "读取主轴功率与传动效率",
              "按功率÷速度核算主切削力",
              "对照刀具允许切削力与夹具夹紧力",
              "校验进给量与背吃刀量是否匹配",
              "输出切削参数卡与刀具更换周期"],
         script="""# 34 通用设备 · 切削力
power, speed, eff = 7.5, 120.0, 0.8
force = power * 1000 * eff / speed
assert 20 < force < 100
print("行业卡执行回执 34 通用设备 · 切削力=", round(force, 1), "N · 余量=", round(force / 60 * 100, 1), "%")
""",
         metrics=["主切削力 N", "主轴功率 kW", "刀具寿命 件"],
         deliverables=["切削参数卡", "刀具更换计划"]),
    dict(code="35", title="专机节拍与产线产能测算",
         goal="按各工位工时核算瓶颈节拍与小时产能，给出平衡率改进",
         sop=["分解各工位作业要素并测时",
              "识别瓶颈工位与等待浪费",
              "按瓶颈工时核算小时产能",
              "乘 OEE 折算班产与日产",
              "核算产线平衡率与改善空间",
              "输出工位重排与人员配置方案"],
         script="""# 35 专用设备 · 产线节拍
times, oee, hours = [12, 9, 15, 8, 10, 7], 0.85, 8.0
cycle = max(times)
hourly = 3600 / cycle * oee
shift = hourly * hours
balance = sum(times) / (cycle * len(times))
assert 1400 < shift < 1900
print("行业卡执行回执 35 专用设备 · 节拍=", cycle, "s · 班产=", round(shift), "件 · 平衡率=", round(balance * 100, 1), "%")
""",
         metrics=["瓶颈节拍 s", "班产 件", "产线平衡率 %"],
         deliverables=["测时记录", "产线平衡方案"]),
    dict(code="36", title="整车节拍与续航里程核算",
         goal="按总装节拍核算 JPH 与班产，按电池容量核算续航",
         sop=["测定总装线各工位节拍与瓶颈",
              "按 3600÷节拍核算 JPH",
              "乘 OEE 与班次时长核算班产",
              "读取电池容量与百公里电耗",
              "按容量÷电耗核算理论续航并打折",
              "输出提产与能耗优化建议"],
         script="""# 36 汽车制造 · JPH 与续航
cycle, oee, hours, battery, kwh100 = 55.0, 0.9, 16.0, 60.0, 15.0
jph = 3600 / cycle
shift = jph * oee * hours
range_km = battery / kwh100 * 100 * 0.85
assert 800 < shift < 1100
print("行业卡执行回执 36 汽车 · JPH=", round(jph, 1), "· 班产=", round(shift), "台 · 续航=", round(range_km), "km")
""",
         metrics=["JPH", "班产 台", "续航 km"],
         deliverables=["节拍分析表", "续航测算单"]),
    dict(code="37", title="运输设备燃油消耗与航程核算",
         goal="按功率、油耗率与航时核算燃油消耗，校验载重航程",
         sop=["确认发动机额定功率与燃油消耗率",
              "按功率×油耗率×航时核算总燃油",
              "扣除备份油与滑行油量",
              "按载重与气动效率核算航程",
              "对照航线备降要求校验油量",
              "输出加油计划与节油措施"],
         script="""# 37 运输设备 · 燃油与航程
power, rate, hours, reserve = 4000.0, 0.19, 5.0, 0.15
fuel = power * rate * hours / 1000
usable = fuel * (1 - reserve)
assert 3.0 < usable < 3.5
print("行业卡执行回执 37 运输设备 · 总燃油=", round(fuel, 2), "t · 可用=", round(usable, 2), "t")
""",
         metrics=["总燃油 t", "小时耗油 t/h", "航程 km"],
         deliverables=["加油计划", "节油措施单"]),
    dict(code="38", title="配电线路压降与变压器负载率",
         goal="按电流、电阻与长度核算线路压降，校验变压器负载率",
         sop=["确认线路截面、材质与长度",
              "读取负荷电流与功率因数",
              "按 √3×I×R×L 核算三相压降",
              "核算压降率是否超过 5%",
              "按视在功率核算变压器负载率",
              "输出增容或无功补偿建议"],
         script="""# 38 电气机械 · 线路压降
current, r, length, voltage = 200.0, 0.075, 0.3, 380.0
drop = 1.732 * current * r * length
rate = drop / voltage
assert 0 < rate < 0.05
print("行业卡执行回执 38 电气 · 压降=", round(drop, 2), "V · 压降率=", round(rate * 100, 2), "%")
""",
         metrics=["线路压降 V", "压降率 %", "变压器负载率 %"],
         deliverables=["压降计算书", "增容建议"]),
    dict(code="39", title="SMT 贴片产能与直通率核算",
         goal="按贴片速度与点数核算小时产能，核算直通率与不良成本",
         sop=["统计单板贴片点数与拼板数",
              "读取贴片机 CPH 与实际 OEE",
              "按 CPH×OEE÷点数核算小时产能",
              "统计各工序不良与返修数",
              "核算直通率与不良成本",
              "输出换线优化与不良改善单"],
         script="""# 39 电子设备 · SMT 产能
cph, oee, points, boards = 30000.0, 0.85, 240.0, 1
hourly = cph * oee / points * boards
fpy = 0.965
assert 80 < hourly < 140
print("行业卡执行回执 39 电子 · 小时产能=", round(hourly, 1), "板/h · 直通率=", round(fpy * 100, 1), "%")
""",
         metrics=["小时产能 板/h", "直通率 %", "不良成本 元/月"],
         deliverables=["产能测算表", "不良改善单"]),
    dict(code="40", title="仪器示值误差与不确定度评定",
         goal="按标准值与示值核算误差，合成标准不确定度并判定合格",
         sop=["确认被检量程与标准器等级",
              "在量程点重复测量并记录示值",
              "按示值减标准值核算示值误差",
              "按 A 类与 B 类分量合成不确定度",
              "按最大允许误差判定合格性",
              "输出校准证书与修正建议"],
         script="""# 40 仪器仪表 · 误差与不确定度
indicated, standard, ua, ub = 100.4, 100.0, 0.12, 0.08
error = indicated - standard
u = (ua * ua + ub * ub) ** 0.5
assert abs(error) < 1.0
print("行业卡执行回执 40 仪器 · 示值误差=", round(error, 3), "· 合成不确定度=", round(u, 3), "· 合格=", abs(error) < 0.5)
""",
         metrics=["示值误差", "合成不确定度", "合格判定"],
         deliverables=["校准证书", "不确定度评定表"]),
    dict(code="41", title="制造产线 OEE 与损失分析",
         goal="按可用率、性能率与良品率核算 OEE，定位六大损失",
         sop=["记录计划开机时间与实际停机时间",
              "统计理论节拍与实际产量",
              "核算可用率、性能率与良品率",
              "三项相乘得 OEE",
              "按停机、换型、空转、速度、不良、试机分类损失",
              "输出 Top3 损失改善计划"],
         script="""# 41 其他制造 · OEE
availability, performance, quality = 0.90, 0.95, 0.98
oee = availability * performance * quality
assert 0.75 < oee < 0.9
print("行业卡执行回执 41 制造 · OEE=", round(oee * 100, 1), "% · 损失=", round((1 - oee) * 100, 1), "%")
""",
         metrics=["OEE %", "停机时间 h", "良品率 %"],
         deliverables=["OEE 日报", "损失改善计划"]),
    dict(code="42", title="再生资源回收率与碳减排核算",
         goal="按废弃物收集量与再生量核算回收率，核算碳减排量",
         sop=["统计废弃物产生量与可回收量",
              "记录再生资源实际回收量",
              "核算回收率与资源化率",
              "按再生量×减排因子核算碳减排",
              "对照台账校验计量误差",
              "输出回收网络优化与合规建议"],
         script="""# 42 废弃资源利用 · 回收率与减排
waste, recycled, factor = 1200.0, 780.0, 1.8
rate = recycled / waste
reduction = recycled * factor / 1000
assert 0.6 < rate < 0.75
print("行业卡执行回执 42 再生资源 · 回收率=", round(rate * 100, 1), "% · 碳减排=", round(reduction, 1), "tCO2e")
""",
         metrics=["回收率 %", "资源化率 %", "碳减排 tCO₂e"],
         deliverables=["回收台账", "碳减排核算书"]),
    dict(code="43", title="设备维修 MTBF/MTTR 与可用度",
         goal="按运行时间与故障次数核算 MTBF、MTTR 与设备可用度",
         sop=["导出设备运行时间与故障工单",
              "统计故障次数与维修总工时",
              "核算 MTBF 与 MTTR",
              "计算设备可用度",
              "按故障模式做 Pareto 分析",
              "输出预防性维护与备件计划"],
         script="""# 43 设备修理 · MTBF 与可用度
run_hours, failures, repair_hours = 2000.0, 8, 24.0
mtbf = run_hours / failures
mttr = repair_hours / failures
availability = mtbf / (mtbf + mttr)
assert 0.95 < availability < 1.0
print("行业卡执行回执 43 维修 · MTBF=", round(mtbf, 1), "h · MTTR=", round(mttr, 1), "h · 可用度=", round(availability * 100, 2), "%")
""",
         metrics=["MTBF h", "MTTR h", "设备可用度 %"],
         deliverables=["维修分析报告", "备件计划"]),
    dict(code="44", title="发电煤耗与厂用电率核算",
         goal="按标煤消耗与发电量核算供电煤耗，校验厂用电率",
         sop=["统计入炉标煤量与发电量",
              "核算发电煤耗与供电煤耗",
              "统计厂用电量与厂用电率",
              "对照机组设计值与先进值",
              "排查汽耗、真空与锅炉效率",
              "输出节能改造与运行优化单"],
         script="""# 44 电力热力 · 供电煤耗
coal, gen, aux = 900.0, 3000000.0, 0.05
supply = gen * (1 - aux)
rate = coal * 1000000 / supply
assert 280 < rate < 340
print("行业卡执行回执 44 电力 · 供电煤耗=", round(rate, 1), "g/kWh · 厂用电率=", round(aux * 100, 1), "%")
""",
         metrics=["供电煤耗 g/kWh", "厂用电率 %", "锅炉效率 %"],
         deliverables=["煤耗日报", "节能改造单"]),
    dict(code="45", title="燃气管网输气量与泄漏检查",
         goal="按流速与管径核算日输气量，校核泄漏率与巡检周期",
         sop=["确认管道内径、运行压力与流速",
              "按截面积×流速×时间核算输气量",
              "折算标准状态体积与热值",
              "按进出站流量差核算泄漏率",
              "对照规范确定巡检与试压周期",
              "输出巡检计划与泄漏处置流程"],
         script="""# 45 燃气生产供应 · 输气量
diameter, velocity, seconds, pressure = 0.3, 8.0, 86400.0, 0.4
area = 3.1416 * diameter * diameter / 4
volume = area * velocity * seconds * (1 + pressure)
assert 50000 < volume < 90000
print("行业卡执行回执 45 燃气 · 日输气量=", round(volume), "m3 · 泄漏率控制<0.5%")
""",
         metrics=["日输气量 m³", "泄漏率 %", "巡检周期 天"],
         deliverables=["输气日报", "巡检计划"]),
    dict(code="46", title="供水漏损率与产销差核算",
         goal="按供水量与售水量核算漏损率，定位分区计量异常",
         sop=["读取出厂水量与各分区计量水量",
              "汇总售水量与免费供水量",
              "核算产销差与漏损率",
              "按夜间最小流量定位漏点区域",
              "校验水表周期与计量误差",
              "输出分区检漏与管网改造计划"],
         script="""# 46 水的生产供应 · 漏损率
supply, sold, free = 10000.0, 8600.0, 200.0
loss = (supply - sold - free) / supply
assert 0.08 < loss < 0.15
print("行业卡执行回执 46 供水 · 漏损率=", round(loss * 100, 2), "% · 产销差=", round((supply - sold) / supply * 100, 2), "%")
""",
         metrics=["漏损率 %", "产销差 %", "夜间最小流量 m³/h"],
         deliverables=["漏损分析表", "检漏计划"]),
    dict(code="47", title="房屋混凝土与钢筋用量测算",
         goal="按建筑面积与结构形式测算混凝土方量、钢筋含量与成本",
         sop=["确认建筑面积、层数与结构形式",
              "按构件截面与长度汇总混凝土方量",
              "按配筋率核算钢筋含量",
              "套用当地信息价核算材料成本",
              "校验模板与措施费占比",
              "输出限额领料单与成本预警"],
         script="""# 47 房屋建筑 · 混凝土与钢筋
area, thickness, rebar, price = 12000.0, 0.12, 45.0, 480.0
concrete = area * thickness
rebar_t = area * rebar / 1000
cost = concrete * price + rebar_t * 4200
assert 1400 < concrete < 1600
print("行业卡执行回执 47 房建 · 混凝土=", round(concrete), "m3 · 钢筋=", round(rebar_t, 1), "t · 材料费=", round(cost / 10000, 1), "万元")
""",
         metrics=["混凝土 m³", "钢筋含量 kg/m²", "材料费 万元"],
         deliverables=["限额领料单", "成本预警表"]),
    dict(code="48", title="土方开挖量与放坡系数核算",
         goal="按基坑尺寸与放坡系数核算开挖量与外运车次",
         sop=["确认基坑长宽深与支护形式",
              "按土质确定放坡系数",
              "按棱台公式核算开挖方量",
              "扣除回填量与基础体积",
              "按车容量核算外运车次",
              "输出土方平衡与弃土场计划"],
         script="""# 48 土木工程 · 土方量
length, width, depth, slope = 40.0, 20.0, 5.0, 0.5
bottom = length * width
top = (length + 2 * slope * depth) * (width + 2 * slope * depth)
volume = depth / 3 * (bottom + top + (bottom * top) ** 0.5)
assert 4000 < volume < 6000
print("行业卡执行回执 48 土木 · 开挖量=", round(volume), "m3 · 外运车次=", round(volume / 12))
""",
         metrics=["开挖量 m³", "回填量 m³", "外运车次"],
         deliverables=["土方平衡表", "弃土计划"]),
    dict(code="49", title="机电安装试压与支架间距校核",
         goal="按工作压力确定试压压力，校核管道支架间距与补偿",
         sop=["确认管道材质、工作压力与介质",
              "按 1.5 倍工作压力确定试验压力",
              "核算保压时间与允许压降",
              "按管径与介质确定支架最大间距",
              "校核热伸长与补偿器选型",
              "输出试压记录与支架布置图"],
         script="""# 49 建筑安装 · 试压压力
working, factor, length, alpha, dt = 1.0, 1.5, 30.0, 0.012, 60.0
test = working * factor
expansion = alpha * length * dt
assert 1.4 < test < 1.6
print("行业卡执行回执 49 安装 · 试压=", round(test, 2), "MPa · 热伸长=", round(expansion, 1), "mm")
""",
         metrics=["试压压力 MPa", "保压时间 min", "热伸长 mm"],
         deliverables=["试压记录", "支架布置图"]),
    dict(code="50", title="装饰涂料用量与 VOC 核算",
         goal="按涂刷面积、遍数与固含量核算涂料用量，核算 VOC 排放",
         sop=["测量墙面与顶棚涂刷面积",
              "确认涂料固含量与理论涂布率",
              "按面积×遍数÷涂布率核算用量",
              "扣除门窗洞口与损耗",
              "按 VOC 含量核算排放量",
              "输出材料计划与环保验收单"],
         script="""# 50 建筑装饰 · 涂料用量
area, coats, coverage, voc = 1800.0, 2, 10.0, 120.0
paint = area * coats / coverage * 1.08
emission = paint * voc / 1000
assert 350 < paint < 450
print("行业卡执行回执 50 装饰 · 涂料=", round(paint, 1), "kg · VOC=", round(emission, 1), "kg")
""",
         metrics=["涂料用量 kg", "VOC 排放 kg", "涂布率 m²/L"],
         deliverables=["材料计划", "环保验收单"]),
    dict(code="51", title="批发毛利与库存周转核算",
         goal="按进销价核算毛利率，按库存核算周转天数与资金占用",
         sop=["汇总品类进货量与进货单价",
              "汇总销售数量、售价与返利",
              "核算毛利额与毛利率",
              "按平均库存核算周转率与周转天数",
              "核算资金占用与仓储成本",
              "输出滞销品处理与补货建议"],
         script="""# 51 批发业 · 毛利与周转
purchase, sale, qty, stock = 80.0, 100.0, 5000, 600000.0
margin = (sale - purchase) / sale
turnover = purchase * qty / stock
days = 360 / turnover
assert 0.15 < margin < 0.25
print("行业卡执行回执 51 批发 · 毛利率=", round(margin * 100, 1), "% · 周转天数=", round(days, 1))
""",
         metrics=["毛利率 %", "周转天数 天", "资金占用 元"],
         deliverables=["毛利分析表", "补货建议"]),
    dict(code="52", title="门店坪效与库存周转核算",
         goal="按销售额与营业面积核算坪效，核算库存周转与缺货率",
         sop=["统计门店月度销售额与客流",
              "确认营业面积与有效陈列面积",
              "按销售额÷面积核算坪效",
              "按平均库存核算周转天数",
              "统计缺货 SKU 与缺货率",
              "输出陈列调整与补货计划"],
         script="""# 52 零售业 · 坪效
sales, area, stock, cost = 900000.0, 300.0, 450000.0, 0.62
per_sqm = sales / area
turnover = sales * cost / stock
assert 2500 < per_sqm < 3500
print("行业卡执行回执 52 零售 · 坪效=", round(per_sqm), "元/m2·月 · 周转=", round(360 / turnover, 1), "天")
""",
         metrics=["坪效 元/m²·月", "库存周转天数", "缺货率 %"],
         deliverables=["坪效分析表", "补货计划"]),
    dict(code="53", title="铁路区间通过能力与运力核算",
         goal="按追踪间隔核算通过能力，按定员核算日运力",
         sop=["确认区间长度、信号制式与追踪间隔",
              "按 1440÷追踪间隔核算日通过列数",
              "乘列车定员与编组辆数核算运力",
              "扣除天窗维修时间影响",
              "对照客流高峰校验运力缺口",
              "输出加开列车与天窗优化建议"],
         script="""# 53 铁路运输 · 通过能力
headway, seats, cars, maintenance = 8.0, 600, 8, 120.0
trains = (1440 - maintenance) / headway
capacity = trains * seats * cars / 8
assert 80000 < capacity < 120000
print("行业卡执行回执 53 铁路 · 日通过=", round(trains), "列 · 运力=", round(capacity), "人")
""",
         metrics=["日通过列数", "日运力 人", "追踪间隔 min"],
         deliverables=["通过能力表", "加开方案"]),
    dict(code="54", title="公路货运运价与超载校核",
         goal="按里程、吨公里价与载重核算运费，校核轴荷是否超限",
         sop=["确认起讫里程、货物重量与车型",
              "按吨公里价核算基础运费",
              "加计装卸、过路与回程空驶成本",
              "按轴数与轴荷限值校核是否超载",
              "核算单趟毛利与油耗",
              "输出报价单与合规装载方案"],
         script="""# 54 道路运输 · 运费与轴荷
distance, price, tons, axles, limit = 800.0, 0.45, 28.0, 4, 10.0
freight = distance * price * tons
per_axle = tons / axles
assert 9000 < freight < 12000
print("行业卡执行回执 54 道路 · 运费=", round(freight), "元 · 轴荷=", round(per_axle, 2), "t · 合规=", per_axle <= limit)
""",
         metrics=["运费 元", "吨公里价 元", "轴荷 t"],
         deliverables=["报价单", "装载方案"]),
    dict(code="55", title="船舶装卸效率与在港时间核算",
         goal="按箱量与装卸效率核算在港时间，优化船期与泊位安排",
         sop=["确认船舶箱量、舱口数与装卸设备配置",
              "测定单机装卸效率与同时作业机数",
              "按箱量÷效率核算装卸作业时间",
              "加计靠离泊、联检与等待时间",
              "对照班期核算滞期风险",
              "输出泊位计划与设备调配方案"],
         script="""# 55 水上运输 · 在港时间
boxes, moves_per_hour, cranes, wait = 1800.0, 28.0, 4, 6.0
work = boxes / (moves_per_hour * cranes)
port = work + wait
assert 15 < port < 30
print("行业卡执行回执 55 水运 · 作业=", round(work, 1), "h · 在港=", round(port, 1), "h")
""",
         metrics=["在港时间 h", "单机效率 箱/h", "滞期风险 天"],
         deliverables=["泊位计划", "设备调配单"]),
    dict(code="56", title="航班客座率与小时油耗核算",
         goal="按旅客数与座位数核算客座率，按航时核算小时油耗",
         sop=["确认机型座位数与执飞旅客数",
              "按旅客÷座位核算客座率",
              "读取航段轮挡时间与加油量",
              "核算小时油耗与航段油耗",
              "对照盈亏平衡客座率判断航线",
              "输出航班调整与收益管理建议"],
         script="""# 56 航空运输 · 客座率
seats, passengers, fuel, block_hours = 180, 148, 9.6, 2.4
load = passengers / seats
hourly = fuel / block_hours
assert 0.7 < load < 0.9
print("行业卡执行回执 56 航空 · 客座率=", round(load * 100, 1), "% · 小时油耗=", round(hourly, 2), "t/h")
""",
         metrics=["客座率 %", "小时油耗 t/h", "盈亏平衡客座率 %"],
         deliverables=["航班分析表", "收益建议"]),
    dict(code="57", title="管道压降与清管周期核算",
         goal="按流量、管径与摩阻系数核算压降，确定清管与增压周期",
         sop=["确认管径、长度、流量与介质密度",
              "按达西公式核算沿程压降",
              "叠加高程差与局部阻力",
              "对照允许压降判断是否需增压",
              "按结蜡与杂质速率确定清管周期",
              "输出清管计划与增压方案"],
         script="""# 57 管道运输 · 沿程压降
import math
f, length, diameter, density, velocity = 0.02, 120000.0, 0.6, 850.0, 1.5
drop = f * length / diameter * density * velocity * velocity / 2 / 1000000
assert 2 < drop < 6
print("行业卡执行回执 57 管道 · 压降=", round(drop, 3), "MPa · 清管周期<30天=", drop < 0.5)
""",
         metrics=["沿程压降 MPa", "清管周期 天", "输量 m³/h"],
         deliverables=["水力计算书", "清管计划"]),
    dict(code="58", title="多式联运门到门时效与成本",
         goal="按各运输段与换装清关时间核算门到门时效，比较全程成本",
         sop=["拆分公路、铁路、水运与末端各段",
              "确认各段里程、时效与单价",
              "加计换装、清关与等待时间",
              "核算门到门总时效与总成本",
              "对照纯公路方案比较性价比",
              "输出联运方案与责任交接单"],
         script="""# 58 多式联运 · 门到门
segments = [(300, 8.0, 0.5), (1200, 20.0, 0.25), (80, 3.0, 0.8)]
hours = 0.0
cost = 0.0
for km, speed, price in segments:
    hours += km / speed + 4
    cost += km * price
assert 120 < hours < 150
print("行业卡执行回执 58 多式联运 · 门到门=", round(hours, 1), "h · 成本=", round(cost), "元")
""",
         metrics=["门到门时效 h", "全程成本 元", "换装次数"],
         deliverables=["联运方案", "交接单"]),
    dict(code="59", title="仓储库容利用率与拣货效率",
         goal="按存储体积与库容核算利用率，按订单行数核算拣货效率",
         sop=["测量库区有效面积与可用高度",
              "统计在库货物体积与库位占用",
              "核算库容利用率与周转率",
              "记录拣货订单行数与作业工时",
              "核算每小时拣货行数与差错率",
              "输出库位优化与波次拣货方案"],
         script="""# 59 仓储 · 利用率与拣货
capacity, stored, lines, hours = 12000.0, 9600.0, 1200, 8.0
util = stored / capacity
pick = lines / hours
assert 0.75 < util < 0.9
print("行业卡执行回执 59 仓储 · 库容利用率=", round(util * 100, 1), "% · 拣货=", round(pick), "行/h")
""",
         metrics=["库容利用率 %", "拣货行/h", "拣货差错率 %"],
         deliverables=["库位优化表", "波次拣货方案"]),
    dict(code="60", title="快递派送时效与妥投率核算",
         goal="按分拣、干线、末端时长核算全程时效，核算妥投率",
         sop=["统计收件到分拣中心时长",
              "记录干线运输与到件扫描时间",
              "统计末端派送时长与签收方式",
              "核算全程时效与超时件占比",
              "统计妥投率、退回率与投诉率",
              "输出网点时效改进与路由优化"],
         script="""# 60 邮政业 · 全程时效
pickup, trunk, last, total = 4.0, 26.0, 8.0, 1000
hours = pickup + trunk + last
rate = 982 / total
assert 30 < hours < 45
print("行业卡执行回执 60 邮政 · 全程=", round(hours, 1), "h · 妥投率=", round(rate * 100, 2), "%")
""",
         metrics=["全程时效 h", "妥投率 %", "投诉率 ‰"],
         deliverables=["时效分析表", "路由优化单"]),
    dict(code="61", title="酒店 RevPAR 与客房成本核算",
         goal="按出租率与平均房价核算 RevPAR，核算单间夜成本",
         sop=["统计可售房数、已售房数与客房收入",
              "核算出租率与平均房价",
              "按出租率×房价核算 RevPAR",
              "汇总人力、能耗与布草洗涤成本",
              "核算单间夜成本与毛利",
              "输出收益管理与能耗控制建议"],
         script="""# 61 住宿业 · RevPAR
rooms, sold, revenue, cost = 200, 148, 65000.0, 21000.0
occ = sold / rooms
adr = revenue / sold
revpar = occ * adr
assert 280 < revpar < 350
print("行业卡执行回执 61 住宿 · 出租率=", round(occ * 100, 1), "% · ADR=", round(adr, 1), "· RevPAR=", round(revpar, 1))
""",
         metrics=["RevPAR 元", "出租率 %", "单间夜成本 元"],
         deliverables=["收益日报", "能耗控制单"]),
    dict(code="62", title="餐厅翻台率与食材成本率核算",
         goal="按客流与座位核算翻台率，核算食材成本率与毛利",
         sop=["统计餐位数、营业餐次与接待客数",
              "按客数÷(座位×餐次)核算翻台率",
              "汇总食材领用与营业收入",
              "核算食材成本率与毛利额",
              "统计退菜率与出餐时长",
              "输出菜单结构与排班优化建议"],
         script="""# 62 餐饮业 · 翻台与成本率
seats, turns, meals, food_cost, revenue = 80, 520, 2, 18000.0, 52000.0
rate = turns / (seats * meals)
cost_rate = food_cost / revenue
assert 2.5 < rate < 4.0
print("行业卡执行回执 62 餐饮 · 翻台率=", round(rate, 2), "· 食材成本率=", round(cost_rate * 100, 1), "%")
""",
         metrics=["翻台率", "食材成本率 %", "出餐时长 min"],
         deliverables=["经营日报", "排班优化单"]),
    dict(code="63", title="基站容量与带宽利用率核算",
         goal="按小区带宽与单用户速率核算承载用户数，核算利用率",
         sop=["确认基站制式、带宽与载波数",
              "测定忙时下行速率与资源利用率",
              "按带宽÷单用户保障速率核算承载用户",
              "统计忙时实际用户数与利用率",
              "对照扩容门限判断是否需加站",
              "输出扩容与载波调度方案"],
         script="""# 63 电信传输 · 基站容量
bandwidth, per_user, sectors, util = 100.0, 2.0, 3, 0.72
capacity = bandwidth / per_user * sectors
users = capacity * util
assert 80 < users < 200
print("行业卡执行回执 63 电信 · 承载=", round(capacity), "户 · 忙时=", round(users), "户 · 利用率=", util)
""",
         metrics=["承载用户数", "带宽利用率 %", "忙时速率 Mbps"],
         deliverables=["容量评估表", "扩容方案"]),
    dict(code="64", title="互联网用户留存与 GMV 测算",
         goal="按新增、留存与转化率测算活跃与 GMV，定位增长瓶颈",
         sop=["统计新增用户与次日、7 日、30 日留存",
              "按留存曲线测算日活与月活",
              "统计访问到下单转化率与客单价",
              "按活跃×转化×客单价测算 GMV",
              "拆解获客成本与回收周期",
              "输出增长实验与渠道优化建议"],
         script="""# 64 互联网 · 留存与 GMV
new_users, d1, conversion, aov = 10000.0, 0.42, 0.035, 168.0
active = new_users * d1
gmv = active * conversion * aov
assert 15000 < gmv < 30000
print("行业卡执行回执 64 互联网 · 次日留存=", round(d1 * 100, 1), "% · GMV=", round(gmv), "元/日")
""",
         metrics=["次日留存 %", "转化率 %", "GMV 元/日"],
         deliverables=["留存报表", "增长实验方案"]),
    dict(code="65", title="软件交付人天与缺陷密度核算",
         goal="按功能点与生产率核算人天，按千行代码核算缺陷密度",
         sop=["拆分需求功能点并确认复杂度",
              "按团队历史生产率核算人天",
              "加计测试、部署与文档工作量",
              "统计提测与上线缺陷数",
              "按千行代码核算缺陷密度",
              "输出排期计划与质量改进单"],
         script="""# 65 软件服务 · 人天与缺陷密度
points, productivity, kloc, defects = 120.0, 1.6, 45.0, 27
days = points * productivity
density = defects / kloc
assert 150 < days < 240
print("行业卡执行回执 65 软件 · 人天=", round(days, 1), "· 缺陷密度=", round(density, 2), "/KLOC")
""",
         metrics=["交付人天", "缺陷密度 /KLOC", "上线准时率 %"],
         deliverables=["排期计划", "质量改进单"]),
    dict(code="66", title="等额本息月供与利息总额测算",
         goal="按本金、年利率与期限测算月供、总利息与还款压力",
         sop=["确认贷款本金、年利率与期限",
              "换算月利率与还款期数",
              "按等额本息公式核算月供",
              "核算总利息与利息占比",
              "按收入核算月供收入比",
              "输出还款计划表与提前还款测算"],
         script="""# 66 货币金融 · 等额本息
principal, annual, years = 1000000.0, 0.042, 20
i = annual / 12
n = years * 12
monthly = principal * i * (1 + i) ** n / ((1 + i) ** n - 1)
total = monthly * n
assert 5800 < monthly < 6500
print("行业卡执行回执 66 货币金融 · 月供=", round(monthly, 2), "元 · 总利息=", round(total - principal, 2), "元")
""",
         metrics=["月供 元", "总利息 元", "月供收入比 %"],
         deliverables=["还款计划表", "提前还款测算"]),
    dict(code="67", title="CAPM 预期收益与估值倍数核算",
         goal="按无风险利率、贝塔与市场溢价核算预期收益，核算 PE/PB",
         sop=["确认无风险利率与市场风险溢价",
              "取可比公司贝塔并去杠杆调整",
              "按 CAPM 核算股权预期收益率",
              "按市值与净利润核算 PE",
              "按净资产核算 PB 并与同业比较",
              "输出估值区间与敏感性分析"],
         script="""# 67 资本市场 · CAPM 与 PE
rf, beta, premium, price, eps = 0.025, 1.15, 0.06, 28.0, 1.6
expected = rf + beta * premium
pe = price / eps
assert 0.08 < expected < 0.12
print("行业卡执行回执 67 资本市场 · 预期收益=", round(expected * 100, 2), "% · PE=", round(pe, 1))
""",
         metrics=["预期收益率 %", "PE", "PB"],
         deliverables=["估值模型", "敏感性分析表"]),
    dict(code="68", title="保费测算与赔付率核算",
         goal="按保额与费率核算保费，按已决赔款核算赔付率与费用率",
         sop=["确认保险标的、保额与费率",
              "按保额×费率核算应收保费",
              "统计已赚保费与已决赔款",
              "核算赔付率与费用率",
              "对照综合成本率判断承保盈亏",
              "输出费率调整与再保安排建议"],
         script="""# 68 保险业 · 保费与赔付率
sum_insured, rate, premium, claims = 5000000.0, 0.0035, 16000.0, 8800.0
due = sum_insured * rate
ratio = claims / premium
assert 9000 < due < 25000
print("行业卡执行回执 68 保险 · 保费=", round(due, 1), "元 · 赔付率=", round(ratio * 100, 1), "%")
""",
         metrics=["保费 元", "赔付率 %", "综合成本率 %"],
         deliverables=["承保测算表", "再保建议"]),
]
