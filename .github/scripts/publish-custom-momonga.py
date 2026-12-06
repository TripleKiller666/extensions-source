"""Write a single-extension Keiyoushi v2 repo (index.pb, index.json, repo.json) for the custom MomonGA build.

Usage: publish-custom-momonga.py <out_dir> <owner/repo> <signing_cert_sha256> <upstream_sha>
"""

import gzip
import json
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import index_pb2  # noqa: E402
from google.protobuf import json_format  # noqa: E402

MODULE_DIR = Path("src/ja/momonga")
out_dir, repository, signing_key, upstream_sha = sys.argv[1:5]
out = Path(out_dir)
raw_base = f"https://raw.githubusercontent.com/{repository}/repo"
owner = repository.split("/")[0]

info = json.loads((MODULE_DIR / "build/keiyoushi-source-info.json").read_text(encoding="utf-8"))
apk = MODULE_DIR / f"build/outputs/apk/release/tachiyomi-{info['module']}-v{info['versionName']}.apk"
jar = MODULE_DIR / f"build/outputs/jar/release/tachiyomi-{info['module']}-v{info['versionName']}.jar"
icon = MODULE_DIR / "res/mipmap-xhdpi/ic_launcher.png"

for sub in ("apk", "jar", "icon"):
    shutil.rmtree(out / sub, ignore_errors=True)
    (out / sub).mkdir(parents=True)
shutil.copy2(apk, out / "apk" / apk.name)
shutil.copy2(jar, out / "jar" / jar.name)
icon_name = f"{info['packageName']}.png"
shutil.copy2(icon, out / "icon" / icon_name)

ext = index_pb2.Extension(
    name=info["name"],
    packageName=info["packageName"],
    resources=index_pb2.Resources(
        apkUrl=f"{raw_base}/apk/{apk.name}",
        jarUrl=f"{raw_base}/jar/{jar.name}",
        iconUrl=f"{raw_base}/icon/{icon_name}",
    ),
    extensionLib=info["extensionLib"],
    versionCode=info["versionCode"],
    versionName=info["versionName"],
    contentWarning=info["contentWarning"],
    sources=[
        index_pb2.Source(
            id=int(source["id"]),
            name=source["name"],
            language=source["lang"],
            homeUrl=source["baseUrl"],
            mirrorUrls=source.get("mirrorUrls", []),
        )
        for source in info["sources"]
    ],
)

index = index_pb2.Index(
    name=f"{owner} MomonGA",
    badgeLabel="MOMO",
    signingKey=signing_key,
    contact=index_pb2.Contact(website=f"https://github.com/{repository}"),
    extensionList=index_pb2.ExtensionList(extensions=[ext]),
)

(out / "index.json").write_text(
    json_format.MessageToJson(index, preserving_proto_field_name=True), encoding="utf-8"
)
(out / "index.pb").write_bytes(gzip.compress(index.SerializeToString(deterministic=True), mtime=0))
(out / "repo.json").write_text(
    json.dumps(
        {
            "index_v2": f"{raw_base}/index.pb",
            "meta": {
                "name": f"{owner} MomonGA",
                "website": f"https://github.com/{repository}",
                "signingKeyFingerprint": signing_key,
            },
        },
        indent=2,
    )
    + "\n",
    encoding="utf-8",
)
(out / "build-state.json").write_text(
    json.dumps({"upstreamSha": upstream_sha, "versionCode": info["versionCode"]}, indent=2) + "\n",
    encoding="utf-8",
)
print(f"Published {info['packageName']} {info['versionName']} ({info['versionCode']})")
