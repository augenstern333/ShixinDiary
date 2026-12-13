"""Run the loopback-only MacBERT service with FastAPI and Uvicorn."""
import argparse
import asyncio
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Annotated, Literal

import uvicorn
from fastapi import FastAPI, Request
from pydantic import BaseModel, StringConstraints, field_validator
from starlette.concurrency import run_in_threadpool
from starlette.responses import JSONResponse

if __package__:
    from .emotion import EmotionPredictor
else:
    from emotion import EmotionPredictor


MAX_CONCURRENT = 10
MAX_BODY_BYTES = 131_072


class DiaryRequest(BaseModel):
    text: Annotated[str, StringConstraints(strict=True, min_length=1)]

    # 纯空白也视作无效正文，FastAPI 会把请求校验错误返回为 HTTP 422。
    @field_validator("text")
    @classmethod
    def reject_whitespace(cls, text: str) -> str:
        if not text.strip():
            raise ValueError("Diary text must contain a non-whitespace character")
        return text


class EmotionResponse(BaseModel):
    model_version: str
    status: Literal["predicted", "no_clear_emotion", "uncertain"]
    primary_emotion: str | None
    display_name: str
    confidence: float


class ErrorResponse(BaseModel):
    error: str


class HealthResponse(BaseModel):
    status: Literal["ok"]
    model_version: str


class LimitPredictionBody:
    """Keep the existing byte limit before FastAPI parses the JSON body."""

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if (scope["type"] != "http" or scope["method"] != "POST"
                or scope["path"] != "/v1/emotion/predict"):
            await self.app(scope, receive, send)
            return

        # 在 JSON 解析前按收到的字节数限长。通过校验后把正文交给 FastAPI。
        body = bytearray()
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return
            chunk = message.get("body", b"")
            if len(body) + len(chunk) > MAX_BODY_BYTES:
                await JSONResponse({"error": "body_too_large"}, 413)(scope, receive, send)
                return
            body.extend(chunk)
            if not message.get("more_body", False):
                break

        buffered = True

        async def receive_body():
            nonlocal buffered
            if buffered:
                buffered = False
                return {"type": "http.request", "body": bytes(body), "more_body": False}
            return await receive()

        await self.app(scope, receive_body, send)


def create_app(model_dir: Path = Path("release/model"), device: str | None = None) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI):
        # 启动时从部署目录加载一份 MacBERT 权重和分词器，各请求复用这一份模型。
        app.state.predictor = await run_in_threadpool(EmotionPredictor, model_dir, device)
        app.state.slots = asyncio.Semaphore(MAX_CONCURRENT)
        yield

    app = FastAPI(title="Emotion Diary API", version="1.0", lifespan=lifespan)
    app.add_middleware(LimitPredictionBody)

    @app.get("/health", include_in_schema=False)
    async def legacy_health(request: Request):
        # The Android-facing API uses this route to verify the model version.
        return {"model_version": request.app.state.predictor.config["model_version"]}

    @app.get("/api/v1/health", response_model=HealthResponse)
    async def health(request: Request):
        return {"status": "ok", **await legacy_health(request)}

    @app.post(
        "/v1/emotion/predict",
        response_model=EmotionResponse,
        responses={
            413: {"model": ErrorResponse, "description": "Request body too large"},
            503: {"model": ErrorResponse, "description": "All inference slots are busy"},
        },
    )
    async def predict_emotion(diary: DiaryRequest, request: Request):
        slots = request.app.state.slots
        # 推理名额用完时立即返回 503。名额充足时，获取信号量会立即完成。
        if slots.locked():
            return JSONResponse({"error": "MODEL_BUSY"}, 503, headers={"Retry-After": "2"})
        async with slots:
            predictor = request.app.state.predictor
            # 把同步推理交给线程池，事件循环仍可接收请求和响应健康检查。
            return await run_in_threadpool(predictor.predict, diary.text)

    return app


app = create_app()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, default=Path("release/model"))
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--device", choices=["cpu", "cuda"])
    args = parser.parse_args()
    # 服务只监听电脑的回环地址。单工作进程避免重复加载模型权重。
    uvicorn.run(create_app(args.model, args.device), host="127.0.0.1", port=args.port, workers=1)


if __name__ == "__main__":
    main()
