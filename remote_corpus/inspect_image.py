"""Private revision-pinned image inspection through the existing Nexus client."""
import argparse
import io
import json
from concurrent.futures import ThreadPoolExecutor

from .acceptance import verify_original
from .client import Client
from .provider import CorpusError, SHA256, checked_scope, private_file, within


def selected_knowledge(client, scopes, account, asset):
    grants = scopes.get("roots", [])
    if not any(root.get("account") == account and
               "knowledge" in root.get("permissions", []) and
               within(asset["path"], root["path"]) for root in grants):
        return "knowledge_scope_denied", None
    revision = scopes.get("knowledge_revision")
    if not isinstance(revision, str) or not SHA256.fullmatch(revision):
        return "knowledge_snapshot_unavailable", None
    response = client.json("/v1/knowledge/changes", dict(
        account=account, knowledge_revision=revision, assets=[
            dict(asset_id=asset["asset_id"], revision=asset["revision"])]))
    items = response.get("items", [])
    if response.get("knowledge_revision") != revision or len(items) != 1:
        raise CorpusError("knowledge_snapshot_changed", 409)
    item = items[0]
    if item.get("asset_id") != asset["asset_id"]:
        raise CorpusError("knowledge_asset_identity_conflict", 409)
    if item.get("state") != "changed":
        return item.get("state", "knowledge_unavailable"), None
    if item.get("revision") != asset["revision"]:
        raise CorpusError("knowledge_asset_identity_conflict", 409)
    return "available", dict(revision=revision, value=item["knowledge"])


def load_selected(client, request, decode):
    """Keep the original in memory and render only after checksum verification."""
    identifier = request.get("asset_id")
    revision = request.get("revision")
    account = checked_scope(request.get("account"))
    if (not isinstance(identifier, str) or not identifier.startswith("terabox:" + account + ":")
            or not isinstance(revision, str) or not SHA256.fullmatch(revision)):
        raise CorpusError("original_identity_and_revision_required")
    scopes = client.scopes()
    if scopes.get("grant_id") != checked_scope(request.get("grant_id")):
        raise CorpusError("inspection_grant_identity_conflict", 409)
    asset = client.asset(account, asset_id=identifier, path=request.get("path"), revision=revision)
    if asset.get("asset_id") != identifier or asset.get("revision") != revision:
        raise CorpusError("original_identity_and_revision_required", 409)
    with io.BytesIO() as data:
        receipt = verify_original(client, asset, 128 * 1024 * 1024, consume=data.write)
        data.seek(0)
        image = decode(data, (receipt["width"], receipt["height"]))
    try:
        knowledge = selected_knowledge(client, scopes, account, asset)
        if client.scopes().get("grant_id") != scopes["grant_id"]:
            raise CorpusError("inspection_grant_identity_conflict", 409)
        return image, knowledge, scopes["grant_id"]
    except Exception:
        image.close()
        raise


def decode_image(stream, dimensions):
    from PIL import Image, ImageOps
    if dimensions[0] * dimensions[1] > 80_000_000:
        raise CorpusError("inspection_raster_size_limit")
    try:
        with Image.open(stream) as source:
            if source.size != dimensions:
                raise CorpusError("decoded_dimensions_differ", 409)
            source.load()
            return ImageOps.exif_transpose(source).convert("RGB")
    except (OSError, Image.DecompressionBombError) as error:
        raise CorpusError("original_pixels_could_not_be_decoded", 409) from error


def show(image, knowledge, client, grant_id):
    import tkinter as tk
    from PIL import ImageTk
    root = tk.Tk()
    root.title("Nexus original inspection")
    root.geometry("1000x760")
    controls = tk.Frame(root)
    controls.pack(fill="x")
    authorization = ThreadPoolExecutor(max_workers=1)
    try:
        canvas = tk.Canvas(root, background="#181818")
        canvas.pack(fill="both", expand=True)
        # A cropped viewport keeps the full-resolution image inspectable
        # without generating a second full-size display raster.
        state = dict(native=False, x=0, y=0, start=None, display=None)

        def paint(_event=None):
            w, h = max(1, canvas.winfo_width()), max(1, canvas.winfo_height())
            if state["native"]:
                x = min(max(0, state["x"]), max(0, image.width - w))
                y = min(max(0, state["y"]), max(0, image.height - h))
                state.update(x=x, y=y)
                frame = image.crop((x, y, min(image.width, x+w), min(image.height, y+h)))
            else:
                ratio = min(w / image.width, h / image.height, 1)
                frame = image.resize((max(1, int(image.width * ratio)),
                                      max(1, int(image.height * ratio))))
            try:
                state["display"] = ImageTk.PhotoImage(frame)
            finally:
                frame.close()
            canvas.delete("all")
            canvas.create_image(w//2, h//2, image=state["display"])

        def zoom(native):
            state["native"] = native
            paint()

        def pan(event):
            if state["native"] and state["start"] is not None:
                x, y = state["start"]
                state.update(x=state["x"]+x-event.x, y=state["y"]+y-event.y,
                             start=(event.x, event.y))
                paint()

        def verify_session():
            pending = authorization.submit(client.scopes)
            root.after(100, lambda: check_session(pending))

        def check_session(pending):
            if not pending.done():
                root.after(100, lambda: check_session(pending))
                return
            try:
                if pending.result().get("grant_id") != grant_id:
                    raise CorpusError("inspection_grant_identity_conflict", 409)
            except CorpusError:
                root.destroy()
                return
            root.after(15_000, verify_session)

        status, snapshot = knowledge
        tk.Button(controls, text="Fit", command=lambda: zoom(False)).pack(side="left")
        tk.Button(controls, text="1:1 · Drag to pan", command=lambda: zoom(True)).pack(side="left")
        tk.Label(controls, text=f"{image.width} × {image.height} · {status.replace('_', ' ')}").pack(side="left")
        if snapshot is not None:
            from tkinter import messagebox
            data = snapshot["value"]
            detail = dict(revision=snapshot["revision"], status=data.get("knowledge_status"),
                          tags=data.get("canonical_tags"), ratings=data.get("ratings"))
            tk.Button(controls, text="Tags and rating", command=lambda: messagebox.showinfo(
                "Pinned Nexus knowledge", json.dumps(detail, ensure_ascii=False, indent=2))).pack(side="right")
        canvas.bind("<Configure>", paint)
        canvas.bind("<ButtonPress-1>", lambda event: state.update(start=(event.x, event.y)))
        canvas.bind("<B1-Motion>", pan)
        root.after(15_000, verify_session)
        root.mainloop()
    finally:
        authorization.shutdown(wait=False, cancel_futures=True)
        image.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--request-file", required=True, help="Owner-private JSON inspection request")
    args = parser.parse_args()
    try:
        request = json.loads(private_file(args.request_file, 64*1024))
        client = Client(request["origin"], request["token_file"], request.get("ca_file"), retry_budget=0)
        image, knowledge, grant = load_selected(client, request, decode_image)
        show(image, knowledge, client, grant)
    except ImportError:
        parser.exit(1, "Nexus inspection requires Tk and Pillow on the viewing client.\n")
    except CorpusError as error:
        parser.exit(1, f"Nexus inspection: {error.code}\n")


if __name__ == "__main__":
    main()
