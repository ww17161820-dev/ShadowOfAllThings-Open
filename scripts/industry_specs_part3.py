#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""行业卡源数据 · 第 3 部分（GB/T 4754—2017 大类 69–97）。"""

SPECS = [
    dict(code="69", title="融资租赁租金与杠杆率测算",
         goal="按本金、利率与期数测算租金，核算杠杆率与风险敞口",
         sop=["确认租赁物价值、首付比例与租期",
              "按资金成本与手续费确定租赁利率",
              "按等额租金测算每期租金与利息",
              "核算总资产与净资产杠杆率",
              "评估承租人偿付能力与担保措施",
              "输出租金表与风险缓释方案"],
         script="""# 69 其他金融 · 租金与杠杆
principal, rate, periods, equity = 8000000.0, 0.065, 36, 2000000.0
total_interest = principal * rate * periods / 12
rent = (principal + total_interest) / periods
leverage = (principal + equity) / equity
assert 240000 < rent < 280000
print("行业卡执行回执 69 其他金融 · 月租金=", round(rent), "元 · 杠杆率=", round(leverage, 2))
""",
         metrics=["月租金 元", "总利息 元", "杠杆率"],
         deliverables=["租金测算表", "风险缓释方案"]),
    dict(code="70", title="商业地产租金回报与去化周期",
         goal="按年租金与总价核算回报率，按库存与月销核算去化周期",
         sop=["确认物业总价、可租面积与租金单价",
              "按年租金核算租金回报率",
              "扣除物业费、税费与空置损失",
              "统计可售库存与月均去化面积",
              "核算去化周期与现金流回正时间",
              "输出定价与招商调整建议"],
         script="""# 70 房地产业 · 回报率与去化
price, area, rent, stock, monthly = 12000.0, 800.0, 3.2, 45000.0, 3800.0
income = area * rent * 365 / 10000
yield_rate = income / price
months = stock / monthly
assert 0.006 < yield_rate < 0.01
print("行业卡执行回执 70 房地产 · 年租金=", round(income, 1), "万元 · 回报率=", round(yield_rate * 100, 2), "% · 去化=", round(months, 1), "月")
""",
         metrics=["租金回报率 %", "去化周期 月", "空置率 %"],
         deliverables=["回报测算表", "招商调整单"]),
    dict(code="71", title="设备租赁利用率与押金测算",
         goal="按可租天数与出租天数核算利用率，测算押金与回本周期",
         sop=["统计设备可租天数与维修停机天数",
              "记录实际出租天数与租金收入",
              "核算设备利用率与单机月收入",
              "按设备原值与残值核算回本周期",
              "按风险敞口确定押金比例",
              "输出调价与维保计划"],
         script="""# 71 租赁业 · 利用率与回本
days, rented, price, cost, deposit = 300, 225, 380.0, 260000.0, 0.15
util = rented / days
monthly = rented * price / 12
payback = cost / (monthly * 12)
assert 0.7 < util < 0.85
print("行业卡执行回执 71 租赁 · 利用率=", round(util * 100, 1), "% · 回本=", round(payback, 2), "年 · 押金=", round(cost * deposit))
""",
         metrics=["设备利用率 %", "回本周期 年", "押金 元"],
         deliverables=["利用率报表", "维保计划"]),
    dict(code="72", title="商务咨询项目报价与毛利核算",
         goal="按人天成本与目标毛利率核算报价，校验项目毛利",
         sop=["拆解项目范围与交付物清单",
              "按角色估算人天与差旅成本",
              "核算人天综合成本",
              "按目标毛利率反算报价",
              "加计税费与风险准备金",
              "输出报价单与里程碑收款计划"],
         script="""# 72 商务服务 · 报价与毛利
days, cost_per_day, margin, tax = 120.0, 1800.0, 0.35, 0.06
cost = days * cost_per_day
quote = cost / (1 - margin) * (1 + tax)
gross = quote / (1 + tax) - cost
assert 300000 < quote < 400000
print("行业卡执行回执 72 商务服务 · 报价=", round(quote), "元 · 毛利=", round(gross), "元")
""",
         metrics=["报价 元", "毛利率 %", "人天成本 元"],
         deliverables=["报价单", "收款计划"]),
    dict(code="73", title="研发投入强度与项目成功率",
         goal="按研发费用与营收核算投入强度，按立项与结项核算成功率",
         sop=["归集人员、材料、设备与委外研发费用",
              "确认营业收入与研发资本化比例",
              "核算研发投入强度",
              "统计立项数与按期结项数",
              "核算项目成功率与成果转化率",
              "输出研发预算与项目组合建议"],
         script="""# 73 研究和试验发展 · 投入强度
revenue, rd, projects, completed = 8000.0, 520.0, 24, 18
intensity = rd / revenue
success = completed / projects
assert 0.05 < intensity < 0.08
print("行业卡执行回执 73 研发 · 投入强度=", round(intensity * 100, 2), "% · 成功率=", round(success * 100, 1), "%")
""",
         metrics=["研发投入强度 %", "项目成功率 %", "成果转化率 %"],
         deliverables=["研发预算表", "项目组合建议"]),
    dict(code="74", title="检测结果判定与测量不确定度",
         goal="按测得值与允差判定合格，评估不确定度对判定的影响",
         sop=["确认检测项目、标准限值与允差",
              "按规程完成检测并记录测得值",
              "评定测量不确定度",
              "按共享风险原则做合格判定",
              "复核设备校准状态与环境条件",
              "输出检测报告与不确定度说明"],
         script="""# 74 专业技术服务 · 合格判定
measured, limit, tol, u = 0.048, 0.05, 0.005, 0.0012
error = abs(measured - limit)
guarded = measured + u < limit + tol
assert error < 0.01
print("行业卡执行回执 74 检测 · 测得=", measured, "· 限值=", limit, "· 判定=", guarded)
""",
         metrics=["测得值", "不确定度", "合格判定"],
         deliverables=["检测报告", "不确定度评定表"]),
    dict(code="75", title="技术转移合同额与转化率核算",
         goal="按成果数与转化项目数核算转化率，核算技术合同成交额",
         sop=["盘点可转化科技成果与专利",
              "统计签约转化项目数与合同额",
              "核算成果转化率与到款率",
              "按行业benchmark校验合同单价",
              "核算技术经理人服务费",
              "输出重点成果推介与路演计划"],
         script="""# 75 科技推广 · 转化率与合同额
achievements, converted, contract, received = 60, 21, 1800.0, 1260.0
rate = converted / achievements
collection = received / contract
assert 0.3 < rate < 0.45
print("行业卡执行回执 75 科技推广 · 转化率=", round(rate * 100, 1), "% · 到款率=", round(collection * 100, 1), "%")
""",
         metrics=["成果转化率 %", "合同额 万元", "到款率 %"],
         deliverables=["成果推介册", "路演计划"]),
    dict(code="76", title="灌溉需水量与水库可供水核算",
         goal="按灌溉面积与灌水定额核算需水，核算水库可供水量与缺口",
         sop=["确认灌溉面积、作物与灌溉制度",
              "按灌水定额×次数核算毛需水量",
              "扣除有效降雨与土壤水",
              "按兴利库容与来水核算可供水量",
              "核算供需缺口与缺水率",
              "输出配水计划与节水措施"],
         script="""# 76 水利管理 · 灌溉供需
area, quota, times, storage, inflow = 50000.0, 600.0, 3, 2600.0, 900.0
need = area * quota * times / 10000
supply = storage + inflow
gap = need - supply
assert 8000 < need < 10000
print("行业卡执行回执 76 水利 · 需水=", round(need), "万m3 · 可供=", round(supply), "万m3 · 缺口=", round(gap), "万m3")
""",
         metrics=["灌溉需水 万m³", "可供水量 万m³", "缺水率 %"],
         deliverables=["配水计划", "节水措施单"]),
    dict(code="77", title="污染治理去除率与排放达标核算",
         goal="按进出口浓度核算去除率，判定排放是否达标并核算削减量",
         sop=["确认治理工艺、风量与运行负荷",
              "采样检测进口与出口浓度",
              "按浓度差÷进口浓度核算去除率",
              "对照排放标准判定达标情况",
              "按风量×浓度×时间核算削减量",
              "输出运行优化与超标应急处置"],
         script="""# 77 生态环保 · 去除率
inlet, outlet, flow, limit = 800.0, 60.0, 20000.0, 100.0
rate = (inlet - outlet) / inlet
removed = flow * (inlet - outlet) / 1000000 * 24
assert 0.9 < rate < 1.0
print("行业卡执行回执 77 环保 · 去除率=", round(rate * 100, 1), "% · 日削减=", round(removed, 1), "kg · 达标=", outlet <= limit)
""",
         metrics=["去除率 %", "排放浓度 mg/m³", "日削减量 kg"],
         deliverables=["治理运行日报", "超标应急卡"]),
    dict(code="78", title="市政路灯能耗与设施完好率",
         goal="按灯具功率与亮灯时长核算能耗，核算设施完好率与养护计划",
         sop=["统计路灯数量、功率与亮灯时长",
              "按功率×数量×时长核算月耗电",
              "核算电费与单灯运维成本",
              "巡检统计亮灯率与设施完好率",
              "按故障类型制定养护周期",
              "输出节能改造与巡检计划"],
         script="""# 78 公共设施 · 路灯能耗
lamps, watt, hours, broken = 12000, 120.0, 11.0, 180
energy = lamps * watt * hours * 30 / 1000
intact = (lamps - broken) / lamps
assert 400000 < energy < 600000
print("行业卡执行回执 78 公共设施 · 月耗电=", round(energy), "kWh · 完好率=", round(intact * 100, 2), "%")
""",
         metrics=["月耗电 kWh", "亮灯率 %", "单灯运维成本 元"],
         deliverables=["能耗报表", "巡检计划"]),
    dict(code="79", title="土地容积率与建筑密度核算",
         goal="按用地面积与建筑面积核算容积率，校验规划条件",
         sop=["确认出让用地面积与规划条件",
              "统计地上建筑面积与基底面积",
              "按建筑面积÷用地面积核算容积率",
              "按基底面积÷用地面积核算建筑密度",
              "校验绿地率与日照间距",
              "输出规划指标复核表与调整建议"],
         script="""# 79 土地管理 · 容积率
land, floor_area, footprint, green = 20000.0, 48000.0, 6000.0, 7000.0
far = floor_area / land
density = footprint / land
green_rate = green / land
assert 2.0 < far < 3.0
print("行业卡执行回执 79 土地管理 · 容积率=", round(far, 2), "· 密度=", round(density * 100, 1), "% · 绿地率=", round(green_rate * 100, 1), "%")
""",
         metrics=["容积率", "建筑密度 %", "绿地率 %"],
         deliverables=["规划指标复核表", "调整建议"]),
    dict(code="80", title="家政服务时薪与复购率核算",
         goal="按服务收费与工时核算时薪，核算复购率与阿姨利用率",
         sop=["统计订单数、服务工时与收费",
              "扣除平台佣金与耗材成本",
              "核算有效时薪与人均产值",
              "统计复购客户与复购率",
              "按阿姨在岗工时核算利用率",
              "输出定价与排班优化建议"],
         script="""# 80 居民服务 · 时薪与复购
orders, hours, fee, commission, repeat = 320, 960.0, 60.0, 0.15, 128
hourly = orders * fee / hours * (1 - commission)
repeat_rate = repeat / orders
assert 15 < hourly < 25
print("行业卡执行回执 80 居民服务 · 时薪=", round(hourly, 2), "元 · 复购率=", round(repeat_rate * 100, 1), "%")
""",
         metrics=["有效时薪 元", "复购率 %", "在岗利用率 %"],
         deliverables=["时薪测算表", "排班优化单"]),
    dict(code="81", title="维修工时定价与返修率核算",
         goal="按工时定额与配件成本核算维修毛利，核算返修率",
         sop=["确认故障类型与标准工时定额",
              "按工时单价核算工时费",
              "核算配件成本与加价率",
              "汇总收费与毛利",
              "统计返修工单与返修率",
              "输出定价与质检改进单"],
         script="""# 81 修理业 · 工时毛利与返修
hours, rate, parts, charge, rework, total = 2.5, 160.0, 220.0, 780.0, 3, 120
gross = charge - hours * rate * 0.5 - parts
rework_rate = rework / total
assert 0.3 < gross / charge < 0.5
print("行业卡执行回执 81 修理 · 毛利=", round(gross), "元 · 毛利率=", round(gross / charge * 100, 1), "% · 返修率=", round(rework_rate * 100, 2), "%")
""",
         metrics=["单均毛利 元", "毛利率 %", "返修率 %"],
         deliverables=["维修报价单", "质检改进单"]),
    dict(code="82", title="服务 SLA 达标率与工单时效",
         goal="按承诺时限与工单完成情况核算 SLA 达标率，定位超时环节",
         sop=["梳理服务目录与各类 SLA 承诺时限",
              "导出工单受理、响应与完成时间",
              "按工单核算响应与解决达标情况",
              "汇总 SLA 达标率与超时工单",
              "按环节做超时原因分析",
              "输出流程优化与考核建议"],
         script="""# 82 其他服务 · SLA 达标率
tickets, on_time, response, limit = 2000, 1930, 12.0, 15.0
rate = on_time / tickets
assert 0.95 < rate < 1.0
print("行业卡执行回执 82 其他服务 · SLA达标率=", round(rate * 100, 2), "% · 平均响应=", response, "min")
""",
         metrics=["SLA 达标率 %", "平均响应 min", "超时工单数"],
         deliverables=["SLA 月报", "流程优化单"]),
    dict(code="83", title="培训机构满班率与课消核算",
         goal="按在读人数与容量核算满班率，核算课消率与续费率",
         sop=["统计班级容量、在读人数与开班数",
              "按在读÷容量核算满班率",
              "统计已购课时与实际消耗课时",
              "核算课消率与预收款余额",
              "统计续费人数与续费率",
              "输出排班与续费运营建议"],
         script="""# 83 教育 · 满班率与课消
capacity, enrolled, purchased, consumed = 600, 522, 9600, 8640
full = enrolled / capacity
burn = consumed / purchased
assert 0.8 < full < 0.95
print("行业卡执行回执 83 教育 · 满班率=", round(full * 100, 1), "% · 课消率=", round(burn * 100, 1), "%")
""",
         metrics=["满班率 %", "课消率 %", "续费率 %"],
         deliverables=["班级运营表", "续费方案"]),
    dict(code="84", title="病床使用率与平均住院日核算",
         goal="按占用床日与实有床日核算使用率，核算平均住院日与周转次数",
         sop=["统计实有床位数与开放天数",
              "汇总出院人数与占用总床日",
              "核算病床使用率",
              "核算平均住院日与床位周转次数",
              "对照同级医院标杆定位差距",
              "输出床位调配与临床路径优化建议"],
         script="""# 84 卫生 · 床位使用率
beds, days, inpatients, bed_days = 300, 30, 780, 7380
use = bed_days / (beds * days)
los = bed_days / inpatients
turnover = inpatients / beds
assert 0.75 < use < 0.9
print("行业卡执行回执 84 卫生 · 使用率=", round(use * 100, 1), "% · 平均住院日=", round(los, 1), "天 · 周转=", round(turnover, 1))
""",
         metrics=["病床使用率 %", "平均住院日 天", "床位周转次数"],
         deliverables=["床位运行报表", "临床路径优化单"]),
    dict(code="85", title="社会工作个案结案率与救助覆盖",
         goal="按接案与结案数核算结案率，核算救助覆盖率与转介率",
         sop=["统计接案数、在案数与结案数",
              "按结案÷接案核算结案率",
              "确认辖区困难群体底数与已服务人数",
              "核算救助覆盖率与服务频次",
              "统计转介与资源链接成功率",
              "输出个案管理改进与社区资源地图"],
         script="""# 85 社会工作 · 结案率
cases, closed, target, served = 260, 218, 1200, 936
rate = closed / cases
coverage = served / target
assert 0.8 < rate < 0.9
print("行业卡执行回执 85 社工 · 结案率=", round(rate * 100, 1), "% · 覆盖率=", round(coverage * 100, 1), "%")
""",
         metrics=["个案结案率 %", "救助覆盖率 %", "转介成功率 %"],
         deliverables=["个案台账", "社区资源地图"]),
    dict(code="86", title="图书印数与码洋版税核算",
         goal="按定价与印数核算码洋，按销量与版税率核算版税",
         sop=["确认图书定价、印数与首印数量",
              "按定价×印数核算码洋",
              "统计实际销售与退货数量",
              "按实销×定价×版税率核算版税",
              "核算印制成本与毛利",
              "输出加印与营销建议"],
         script="""# 86 新闻出版 · 码洋与版税
price, print_run, sold, royalty, cost = 68.0, 8000, 6200, 0.08, 12.0
code_value = price * print_run
tax = sold * price * royalty
profit = sold * (price * 0.6 - cost)
assert 400000 < code_value < 600000
print("行业卡执行回执 86 出版 · 码洋=", round(code_value), "元 · 版税=", round(tax), "元 · 毛利=", round(profit), "元")
""",
         metrics=["码洋 元", "版税 元", "退货率 %"],
         deliverables=["印数决策表", "营销建议"]),
    dict(code="87", title="电影票房分账与回本测算",
         goal="按票房与分账比例核算制片方收入，测算回本与盈亏",
         sop=["确认总票房与观影人次",
              "扣除电影专项资金与增值税",
              "按院线、发行与制片分账比例核算",
              "汇总制片方分账收入",
              "对照制作与宣发成本测算回本点",
              "输出排片与宣发调整建议"],
         script="""# 87 影视制作 · 票房分账
box, fund, tax, share, budget = 12000.0, 0.05, 0.033, 0.38, 3500.0
net = box * (1 - fund - tax)
income = net * share
roi = (income - budget) / budget
assert 3500 < income < 5000
print("行业卡执行回执 87 影视 · 分账=", round(income), "万元 · 投资回报率=", round(roi * 100, 1), "%")
""",
         metrics=["制片分账 万元", "投资回报率 %", "回本票房 万元"],
         deliverables=["分账测算表", "宣发调整单"]),
    dict(code="88", title="艺术展览客流与文创收入核算",
         goal="按展期与日均客流核算总客流，核算文创人均消费与毛利",
         sop=["确认展期、开放时长与日均客流",
              "统计门票收入与免票人数",
              "核算总客流与峰值承载",
              "统计文创销售与人均消费",
              "核算文创毛利率与坪效",
              "输出展陈动线与文创选品建议"],
         script="""# 88 文化艺术 · 客流与文创
days, daily, ticket, visitors, spend = 45, 1200, 60.0, 52000, 38.0
total = days * daily
revenue = visitors * spend
margin = revenue * 0.55
assert 50000 < total < 60000
print("行业卡执行回执 88 文化 · 总客流=", total, "· 文创收入=", round(revenue), "元 · 毛利=", round(margin), "元")
""",
         metrics=["总客流 人次", "文创人均消费 元", "文创毛利率 %"],
         deliverables=["展期运营报表", "文创选品建议"]),
    dict(code="89", title="赛事上座率与训练负荷核算",
         goal="按观众数与场馆容量核算上座率，按时长与强度核算训练负荷",
         sop=["确认场馆容量、开票数与实际入场",
              "按入场÷容量核算上座率",
              "统计票务收入与场均收入",
              "按训练时长×心率区间核算训练负荷",
              "对照运动员恢复窗口调整计划",
              "输出票务推广与训练调整建议"],
         script="""# 89 体育 · 上座率与负荷
capacity, attendance, minutes, intensity = 30000, 24600, 90, 0.82
rate = attendance / capacity
load = minutes * intensity
assert 0.75 < rate < 0.9
print("行业卡执行回执 89 体育 · 上座率=", round(rate * 100, 1), "% · 训练负荷=", round(load, 1), "AU")
""",
         metrics=["上座率 %", "训练负荷 AU", "场均收入 元"],
         deliverables=["赛事运营报表", "训练计划"]),
    dict(code="90", title="演出场次票房与场均收益核算",
         goal="按总票房与场次核算场均收益，核算上座率与毛利率",
         sop=["统计演出场次、总票房与观众数",
              "按票房÷场次核算场均收益",
              "按观众÷座位核算平均上座率",
              "核算场租、人力与分成成本",
              "测算场均毛利与盈亏平衡场次",
              "输出巡演城市与票价优化建议"],
         script="""# 90 娱乐业 · 场均票房
shows, box, seats, audience, cost = 24, 960.0, 1500, 21600, 520.0
per_show = box / shows
rate = audience / (seats * shows)
margin = (box - cost) / box
assert 30 < per_show < 50
print("行业卡执行回执 90 娱乐 · 场均票房=", round(per_show, 1), "万元 · 上座率=", round(rate * 100, 1), "% · 毛利率=", round(margin * 100, 1), "%")
""",
         metrics=["场均票房 万元", "上座率 %", "场均毛利 万元"],
         deliverables=["巡演测算表", "票价优化单"]),
    dict(code="91", title="基层党组织三会一课达标核算",
         goal="按支部数与达标项核算达标率，制定党员发展与整改计划",
         sop=["盘点所属支部数与党员人数",
              "统计三会一课、主题党日开展次数",
              "按达标项核算支部达标率",
              "核对发展党员计划与积极分子储备",
              "排查软弱涣散支部与整改事项",
              "输出达标整改清单与年度计划"],
         script="""# 91 党的机关 · 三会一课达标
branches, qualified, members, planned = 86, 81, 1420, 36
rate = qualified / branches
assert 0.9 < rate < 1.0
print("行业卡执行回执 91 党建 · 达标率=", round(rate * 100, 2), "% · 党员=", members, "· 发展计划=", planned)
""",
         metrics=["支部达标率 %", "三会一课次数", "发展党员完成率 %"],
         deliverables=["达标台账", "整改清单"]),
    dict(code="92", title="政务审批时限与办件效率核算",
         goal="按承诺时限与办结件数核算按时办结率，定位超时环节",
         sop=["梳理事项清单与承诺办理时限",
              "导出受理、补正与办结时间",
              "按件核算是否按时办结",
              "核算按时办结率与平均办理时长",
              "分析补正与联办环节超时原因",
              "输出流程再造与告知承诺建议"],
         script="""# 92 国家机构 · 按时办结率
cases, on_time, avg_days, promise = 3600, 3528, 3.2, 5.0
rate = on_time / cases
assert 0.95 < rate < 1.0
print("行业卡执行回执 92 政务 · 按时办结率=", round(rate * 100, 2), "% · 平均=", avg_days, "天")
""",
         metrics=["按时办结率 %", "平均办理时长 天", "补正率 %"],
         deliverables=["办件分析表", "流程再造建议"]),
    dict(code="93", title="政协提案立案率与办复核算",
         goal="按提案数与立案数核算立案率，核算办复率与采纳率",
         sop=["统计委员提案数与立案数",
              "按立案÷提案核算立案率",
              "跟踪交办单位与办复时间",
              "核算办复率与采纳率",
              "梳理重点提案与督办清单",
              "输出提案质量提升与督办建议"],
         script="""# 93 政协机关 · 立案与办复
proposals, filed, replied, adopted = 420, 386, 386, 302
rate = filed / proposals
reply_rate = replied / filed
adopt = adopted / filed
assert 0.9 < rate < 0.95
print("行业卡执行回执 93 政协 · 立案率=", round(rate * 100, 1), "% · 办复率=", round(reply_rate * 100, 1), "% · 采纳率=", round(adopt * 100, 1), "%")
""",
         metrics=["立案率 %", "办复率 %", "采纳率 %"],
         deliverables=["提案分析表", "督办清单"]),
    dict(code="94", title="养老金替代率与缴费测算",
         goal="按退休金与退休前工资核算替代率，测算缴费与待遇缺口",
         sop=["确认退休前平均工资与缴费年限",
              "按个人账户与统筹账户测算养老金",
              "核算养老金替代率",
              "对照目标替代率测算缺口",
              "测算延长缴费与补充养老的改善效果",
              "输出养老规划建议书"],
         script="""# 94 社会保障 · 替代率
salary, pension, years, target = 9000.0, 4950.0, 30, 0.6
rate = pension / salary
gap = target - rate
assert 0.5 < rate < 0.6
print("行业卡执行回执 94 社保 · 替代率=", round(rate * 100, 1), "% · 缺口=", round(gap * 100, 1), "% · 缴费年限=", years)
""",
         metrics=["养老金替代率 %", "缴费年限 年", "待遇缺口 元/月"],
         deliverables=["养老测算表", "规划建议书"]),
    dict(code="95", title="社会组织会员留存与公益支出核算",
         goal="按会员续费与流失核算留存率，核算公益支出占比合规性",
         sop=["统计期初会员、新增与续费会员数",
              "核算会员留存率与流失率",
              "汇总总收入与公益支出",
              "核算公益支出占比是否达标",
              "核对会费标准与会员服务投入",
              "输出会员运营与合规整改建议"],
         script="""# 95 社会组织 · 留存与公益支出
start, renewed, new, income, charity = 1200, 1020, 180, 3600000.0, 2520000.0
retention = renewed / start
ratio = charity / income
assert 0.8 < retention < 0.9
print("行业卡执行回执 95 社会组织 · 留存率=", round(retention * 100, 1), "% · 公益支出占比=", round(ratio * 100, 1), "%")
""",
         metrics=["会员留存率 %", "公益支出占比 %", "会费收缴率 %"],
         deliverables=["会员运营报表", "合规整改单"]),
    dict(code="96", title="基层议事参与率与矛盾化解核算",
         goal="按参与户数与总户数核算议事参与率，核算矛盾化解率",
         sop=["统计辖区常住户数与议事会参与户数",
              "按参与÷总户数核算议事参与率",
              "登记矛盾纠纷件数与化解件数",
              "核算矛盾化解率与回访满意率",
              "梳理高频纠纷与重点人群",
              "输出议事规则与调解力量配置建议"],
         script="""# 96 基层自治 · 参与率与化解率
households, joined, disputes, resolved = 2600, 1560, 148, 139
rate = joined / households
resolve = resolved / disputes
assert 0.55 < rate < 0.65
print("行业卡执行回执 96 基层自治 · 参与率=", round(rate * 100, 1), "% · 化解率=", round(resolve * 100, 1), "%")
""",
         metrics=["议事参与率 %", "矛盾化解率 %", "回访满意率 %"],
         deliverables=["议事记录", "调解力量配置表"]),
    dict(code="97", title="国际组织会费分摊与项目执行核算",
         goal="按分摊比例与预算核算会费，核算项目执行率与结余",
         sop=["确认成员国分摊比例与年度预算",
              "按比例核算应缴会费",
              "统计实缴与欠缴金额",
              "按项目预算与实际支出核算执行率",
              "核算结余与退款安排",
              "输出缴费提醒与项目调整建议"],
         script="""# 97 国际组织 · 会费与执行率
budget, share, paid, project_budget, spent = 120.0, 0.032, 3.5, 18.0, 15.3
due = budget * share
rate = spent / project_budget
assert 3.0 < due < 5.0
print("行业卡执行回执 97 国际组织 · 会费=", round(due, 2), "百万 · 实缴=", paid, "百万 · 执行率=", round(rate * 100, 1), "%")
""",
         metrics=["应缴会费 百万", "项目执行率 %", "结余 百万"],
         deliverables=["会费台账", "项目执行报告"]),
]
