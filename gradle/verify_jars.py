"""Verify that the three production JARs contain their assets and loader entrypoints."""
from pathlib import Path
import struct
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parent.parent
VERSION = next(
    line.partition("=")[2].strip()
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
    if line.startswith("mod_version=")
)
MOD = "ai_advisor_tablet"
PACKAGE = "dev/aiadvisor/tablet/"
TARGETS = (
    ("forge", "forge-1.20.1", "mods.toml", "legacy/AdvisorMod.class", 61, "recipes"),
    ("neoforge/legacy1201", "neoforge-1.20.1", "mods.toml", "legacy/AdvisorMod.class", 61, "recipes"),
    ("neoforge/modern1211", "neoforge-1.21.1", "neoforge.mods.toml", "modern/ModernTablet.class", 65, "recipe"),
)

for module, artifact, metadata, entrypoint, java_major, recipe_folder in TARGETS:
    output = ROOT / module / "build" / "libs" / f"ai-advisor-tablet-{artifact}-{VERSION}.jar"
    with zipfile.ZipFile(output) as jar:
        assert jar.testzip() is None, f"{output.name}: corrupt archive"
        names = set(jar.namelist())
        meta = tomllib.loads(jar.read("META-INF/" + metadata).decode("utf-8"))
        assert (meta["mods"][0]["modId"], meta["mods"][0]["version"]) == (MOD, VERSION)
        if enum_config := meta["mods"][0].get("enumExtensions"):
            assert enum_config in names, f"{output.name}: missing enum extensions"
        required = {
            "pack.mcmeta",
            PACKAGE + entrypoint,
            PACKAGE + "AdvisorRuntime.class",
            PACKAGE + "PersonalLanAi.class",
            PACKAGE + "recipe/RecipePreview.class",
            PACKAGE + "client/TabletScreen.class",
            PACKAGE + "client/ClientItemHints.class",
            PACKAGE + "client/BlueprintProjection.class",
            PACKAGE + "client/FanWelcomeScreen.class",
            PACKAGE + "client/FanPortrait.class",
            f"assets/{MOD}/textures/gui/rika_happy.png",

            PACKAGE + "GameStarterTablet.class",
            PACKAGE + "fan/GameTabletReactions.class",
            PACKAGE + "fan/FanTabletPresence.class",
            PACKAGE + "fan/FanPrankPulse.class",
            PACKAGE + "fan/FanEmotions.class",
            PACKAGE + "client/FanEmotionChart.class",
            PACKAGE + "fan/FanDialogue.class",
            PACKAGE + "fan/FanRecipeCards.class",
            PACKAGE + "fan/GameFan.class",
            PACKAGE + "fan/GameSocialSnapshot.class",
            PACKAGE + "fan/FanSocialContext.class",
            PACKAGE + "fan/FanTaste.class",
            PACKAGE + "fan/FanMusic.class",
            PACKAGE + "client/FanSoundtrack.class",
            PACKAGE + "fan/FanWorldPolicy.class",
            PACKAGE + "client/BlueprintEvents.class",
            PACKAGE + "structure/GameBlueprints.class",
            f"data/{MOD}/{recipe_folder.replace('recipe', 'structure')}/multiblocks/demo_arch.nbt",

            f"assets/{MOD}/models/item/tablet.json",
            f"data/{MOD}/{recipe_folder}/tablet.json",
        }
        assert required <= names, f"{output.name}: absent files: {required - names}"
        for path in (PACKAGE + entrypoint, PACKAGE + "AdvisorRuntime.class", PACKAGE + "PersonalLanAi.class"):
            header = jar.read(path)[:8]
            magic, _, major = struct.unpack(">IHH", header)
            assert magic == 0xCAFEBABE and major == java_major, (output.name, path, major)
        assert not any(p.startswith("com/google/gson/") for p in names), "Do not bundle Minecraft's Gson"
    print(f"{output.relative_to(ROOT)}: OK")
