"""生成身上医疗穿戴物的 BS3D 清单 src/main/resources/bs3d/medical/worn.txtpb 和物品名（中英语言文件里 item.meridian_medical.worn_*）。

每种（布条、绷带缠；膏药贴；夹板绑）× 每个部位一个只在身上的类型，ID、层、互斥层和 MedicalWear.java 里的表一致；
模型 bs3d/medical/models/<类型路径>.bbmodel 有了才写 asset，没有的只登记、不画。

    python3 scripts/worn_manifest.py          # 重写
    python3 scripts/worn_manifest.py --check  # 只核对，不一致退出 1
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "src/main/resources/bs3d/medical/worn.txtpb"
MODELS = ROOT / "src/main/resources/bs3d/medical/models"
LANG = ROOT / "src/main/resources/assets/meridian_medical/lang"

# 部位：(骨, 中文名, 英文名)
PARTS = {
    "head": ("head", "头部", "head"), "neck": ("head", "颈部", "neck"), "chest": ("chest", "胸部", "chest"),
    "abdomen": ("waist", "腹部", "abdomen"), "pelvis": ("pelvis", "骨盆", "pelvis"),
}
for side, zh, en, b in (("left", "左", "left", "l"), ("right", "右", "right", "r")):
    PARTS.update({
        f"{side}_upper_arm": (f"{b}_upper_arm", zh + "上臂", f"{en} upper arm"),
        f"{side}_forearm": (f"{b}_forearm", zh + "前臂", f"{en} forearm"),
        f"{side}_hand": (f"{b}_forearm", zh + "手", f"{en} hand"),
        f"{side}_thigh": (f"{b}_thigh", zh + "大腿", f"{en} thigh"),
        f"{side}_lower_leg": (f"{b}_shin", zh + "小腿", f"{en} lower leg"),
        f"{side}_foot": (f"{b}_foot", zh + "脚", f"{en} foot"),
    })
SEGMENT = {"head": "medicalHead", "chest": "medicalChest", "waist": "medicalWaist", "pelvis": "medicalPelvis",
           "l_upper_arm": "medicalLeftUpperArm", "r_upper_arm": "medicalRightUpperArm",
           "l_forearm": "medicalLeftForearm", "r_forearm": "medicalRightForearm",
           "l_thigh": "medicalLeftThigh", "r_thigh": "medicalRightThigh",
           "l_shin": "medicalLeftShin", "r_shin": "medicalRightShin",
           "l_foot": "medicalLeftFoot", "r_foot": "medicalRightFoot"}
WRAP_PARTS = list(PARTS)
SPLINT_EXCLUDES = {}
for side in ("left", "right"):
    SPLINT_EXCLUDES[f"{side}_upper_arm"] = ["armor_arms", "armor_body"]
    for part in ("forearm", "hand"):
        SPLINT_EXCLUDES[f"{side}_{part}"] = ["armor_arms"]
    for part in ("thigh", "lower_leg"):
        SPLINT_EXCLUDES[f"{side}_{part}"] = ["armor_legs"]
    SPLINT_EXCLUDES[f"{side}_foot"] = ["armor_feet"]
SPLINT_EXCLUDES["pelvis"] = ["armor_legs"]
# 种：(物品路径里的名, 层的前缀, 中文, 英文)
# 包扎物：(类型, 层, 中文名格式, 英文名格式)，{part} 填部位名
REMEDIES = [("cloth_strip", "wrap", "布条（{part}）", "Cloth Strip on {part}"),
            ("bandage", "wrap", "绷带（{part}）", "Bandage on {part}"),
            ("plaster", "plaster", "膏药（{part}）", "Medicated Plaster on {part}"),
            ("splint", "splint", "夹板（{part}）", "Splint on {part}"),
            ("tourniquet", "tourniquet", "止血带（{part}）", "Tourniquet on {part}"),
            ("arm_sling", "sling", "吊臂带（{part}）", "Arm Sling on {part}")]
SLING_PARTS = {"left_forearm": ("左臂", "left arm"), "right_forearm": ("右臂", "right arm")}
# 敷明目膏时盖眼的：和真的眼罩、蒙眼布同一个模型、同一层，只是摘下归医疗附属管
EYE_COVERS = {"eyepatch_left": ("眼罩（左眼）", "Left Eyepatch"), "eyepatch_right": ("眼罩（右眼）", "Right Eyepatch"),
              "blindfold": ("蒙眼布", "Blindfold")}
TOURNIQUET_PARTS = ["left_upper_arm", "right_upper_arm", "left_thigh", "right_thigh"]


def types():
    for remedy, layer, zh, en in REMEDIES:
        parts = {"splint": SPLINT_EXCLUDES, "tourniquet": TOURNIQUET_PARTS, "arm_sling": SLING_PARTS}.get(remedy, WRAP_PARTS)
        for part in parts:
            bone, part_zh, part_en = PARTS[part]
            sling = remedy == "arm_sling"
            if sling:
                part_zh, part_en = SLING_PARTS[part]
            yield {"path": f"worn_{remedy}_{part}", "layer": "kizuna_medical:sling" if sling else f"kizuna_medical:{layer}/{part}",
                   "strap": sling, "bone": bone,
                   "segment": SEGMENT[bone], "excludes": SPLINT_EXCLUDES.get(part, []) if remedy == "splint" else [],
                   "zh": zh.format(part=part_zh), "en": en.format(part=part_en)}
    for cover, (zh, en) in EYE_COVERS.items():
        yield {"path": f"worn_{cover}", "layer": "eyes", "strap": False, "bone": "head", "segment": SEGMENT["head"],
               "excludes": [], "zh": zh, "en": en, "model": cover, "about": "eye_cover_worn"}


def manifest():
    lines = ["# 由 scripts/worn_manifest.py 生成，不要手改。身上的布条、绷带、膏药、夹板、止血带：只在身上，由医疗附属在治疗读满后穿上，",
             "# 在 BS3D 的「脱掉」列表里取下（取下的提示见 MedicalWear，除吊臂带、盖眼的以外取下都消耗掉）。", "version: 1"]
    for t in types():
        lines += ["items {", f'  id: "meridian_medical:{t["path"]}"',
                  f'  description_translation_key: "item.meridian_medical.{t.get("about", "worn")}.description"',
                  '  hidden_from_creative: true',
                  "  wearable {", f'    title: "{t["zh"]}"', f'    model: "meridian_medical:{t["path"]}"',
                  f'    slots {{ layer: "{t["layer"]}" bone: "{t["bone"]}" segment: "{t["segment"]}" }}']
        if t["strap"]:
            # 兜布跟前臂走，挂带跟胸走，算一件
            lines.append(f'    slots {{ layer: "{t["layer"]}" bone: "chest" segment: "medicalChest" }}')
        lines += [f'    excludes: "{layer}"' for layer in t["excludes"]]
        model = t.get("model", t["path"])
        if (MODELS / f"{model}.bbmodel").exists():
            lines.append(f'    asset {{ file: "models/{model}.bbmodel" mode: MODEL_RENDER_MODE_RAW_SEGMENTS }}')
        lines += ["  }", "}"]
    return "\n".join(lines) + "\n"


def lang(name, key):
    path = LANG / f"{name}.json"
    data = json.loads(path.read_text())
    data = {k: v for k, v in data.items() if not k.startswith("item.meridian_medical.worn_")}
    for t in types():
        data[f'item.meridian_medical.{t["path"]}'] = t[key]
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"


def main():
    outputs = {MANIFEST: manifest(), LANG / "zh_cn.json": lang("zh_cn", "zh"), LANG / "en_us.json": lang("en_us", "en")}
    if "--check" in sys.argv:
        stale = [str(p.relative_to(ROOT)) for p, text in outputs.items() if not p.exists() or p.read_text() != text]
        if stale:
            print("过期，重跑 scripts/worn_manifest.py：", ", ".join(stale))
            sys.exit(1)
        return
    for path, text in outputs.items():
        path.write_text(text)
    print(sum(1 for _ in types()), "types")


if __name__ == "__main__":
    main()
