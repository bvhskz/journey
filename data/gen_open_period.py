# -*- coding: utf-8 -*-
"""生成 poi_open_period 15 点周时段种子 CSV。
规则：周闭馆=不写该 weekday 行；午休分段=同一 weekday 写两行；全天=00:00-23:59。
weekday: 1=周一 ... 7=周日。
"""
import csv

CHECKED = "2026-12-10"

# 每个 POI: (source, {weekday: [(open, close, last_entry), ...]}); 未列出的 weekday 即闭馆
POI = {
    "chenjiaci": ("广州本地宝 淡季时间", {
        1: [("09:00","17:30","17:00")], 3: [("09:00","17:30","17:00")],
        4: [("09:00","17:30","17:00")], 5: [("09:00","17:30","17:00")],
        6: [("09:00","17:30","17:00")], 7: [("09:00","17:30","17:00")],  # 周二(2)闭馆
    }),
    "guangdong_museum": ("广东省博物馆官网", {
        w: [("09:00","17:00","16:00")] for w in (2,3,4,5,6,7)  # 周一闭馆
    }),
    "canton_tower": ("广州塔游玩攻略 广州本地宝", {
        w: [("09:30","22:30","22:00")] for w in (1,2,3,4,5,6,7)
    }),
    "shamian": ("同程 全天开放", {
        w: [("00:00","23:59","")] for w in (1,2,3,4,5,6,7)
    }),
    "yongqingfang": ("同程 全天开放 内部展馆9:00-17:30另核", {
        w: [("00:00","23:59","")] for w in (1,2,3,4,5,6,7)
    }),
    "baiyunshan": ("广州本地宝 南门/西门24小时", {
        w: [("00:00","23:59","")] for w in (1,2,3,4,5,6,7)
    }),
    "nanyuewang": ("南越王博物院官网", {
        w: [("09:00","17:30","17:00")] for w in (2,3,4,5,6,7)  # 周一闭馆
    }),
    "yuexiu_park": ("腾讯新闻/越秀公园 园区6:00-22:00(21:30停止入园)", {
        w: [("06:00","22:00","21:30")] for w in (1,2,3,4,5,6,7)
    }),
    "sun_yat_sen_memorial": ("越秀区政府门户/中山纪念堂 主体建筑9:00-17:30", {
        w: [("09:00","17:30","16:45")] for w in (1,2,3,4,5,6,7)
    }),
    "beijing_road": ("高德POI实测 全天开放步行街", {
        w: [("00:00","23:59","")] for w in (1,2,3,4,5,6,7)
    }),
    "cantonese_opera_museum": ("粤剧艺术博物馆公众号 9:00-21:00(20:30停止入馆)", {
        w: [("09:00","21:00","20:30")] for w in (2,3,4,5,6,7)  # 周一闭馆
    }),
    "guangzhou_museum": ("广州市政府门户 镇海楼展区 周一闭馆 9:00-17:30", {
        w: [("09:00","17:30","17:00")] for w in (2,3,4,5,6,7)  # 周一闭馆
    }),
    # 午休分段：周二至周五 9:00-11:00、15:00-17:00；周六 9:00-14:30；周日 13:00-14:30；周一闭馆
    "sacred_heart_cathedral": ("去哪儿/同程 石室圣心大教堂分时段开放", {
        2: [("09:00","11:00",""),("15:00","17:00","")],
        3: [("09:00","11:00",""),("15:00","17:00","")],
        4: [("09:00","11:00",""),("15:00","17:00","")],
        5: [("09:00","11:00",""),("15:00","17:00","")],
        6: [("09:00","14:30","")],
        7: [("13:00","14:30","")],
        # 周一(1)闭馆
    }),
    "guangxiao_temple": ("同程 光孝寺 08:30-16:30", {
        w: [("08:30","16:30","")] for w in (1,2,3,4,5,6,7)
    }),
    # 午休分段 + 周一闭馆：周二至周日 9:30-12:00、14:00-17:30
    "zhao_shaoang_residence": ("荔湾区博物馆公众号 赵少昂旧居陈列馆 9:30-12:00/14:00-17:30", {
        w: [("09:30","12:00",""),("14:00","17:30","17:00")] for w in (2,3,4,5,6,7)
        # 周一闭馆
    }),
}

out = "poi_open_period_15点.csv"
with open(out, "w", encoding="utf-8-sig", newline="") as f:
    w = csv.writer(f)
    w.writerow(["poi_key","weekday","open_time","close_time","last_entry_time","valid_from","valid_to","source","updated_at"])
    for poi, (source, days) in POI.items():
        for wd in sorted(days):
            for op, cl, last in days[wd]:
                w.writerow([poi, wd, op, cl, last, "", "", source, CHECKED])

# 统计
n_poi = len(POI)
n_rows = sum(len(segs) for _, days in POI.values() for segs in days.values())
n_split = sum(1 for _, days in POI.values() if any(len(segs) > 1 for segs in days.values()))
print(f"生成 {out}: {n_poi} 个 POI, {n_rows} 行时段, {n_split} 个 POI 含午休分段")
