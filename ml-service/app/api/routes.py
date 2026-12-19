import hmac
import json
import logging
from pathlib import Path
from typing import Optional
from fastapi import APIRouter, Depends, Header, HTTPException, status, UploadFile, File, Form
from app.config import settings
from app.schemas.prediction import (
    PredictionRequest,
    PredictionResponse,
    HealthResponse,
    FeatureExtractionRequest,
    OCRResponse,
    QRResponse,
    ErrorResponse
)
from app.services.prediction_service import PredictionService
from app.services.feature_service import FeatureService
from app.services.ocr_service import OCRService
from app.ml.model_loader import get_model_container

logger = logging.getLogger("phishshield.ml.routes")
router = APIRouter()

prediction_service = PredictionService()


def verify_ml_api_key(x_ml_api_key: Optional[str] = Header(default=None, alias="X-ML-API-Key")):
    """
    Enforces service-to-service API key authentication when ML_SERVICE_API_KEY is configured,
    and fails closed in production if the key is missing.
    """
    configured_key = (settings.ML_SERVICE_API_KEY or "").strip()
    is_prod = (settings.APP_ENV or "").strip().lower() == "production"

    if is_prod and not configured_key:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={
                "code": "ML_AUTH_NOT_CONFIGURED",
                "message": "ML service authentication key is not configured for production."
            }
        )

    if configured_key:
        provided = (x_ml_api_key or "").strip()
        if not provided or not hmac.compare_digest(provided, configured_key):
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail={
                    "code": "UNAUTHORIZED",
                    "message": "Invalid or missing X-ML-API-Key header."
                }
            )


@router.get("/health", response_model=HealthResponse, tags=["Monitoring"])
def health_check():
    """
    Liveness probe: returns operational status and model loading state.
    """
    container = get_model_container()
    model_meta = container.metadata or {}

    return HealthResponse(
        status="UP",
        service="prahar-ml-service",
        model_loaded=container.is_loaded,
        model_version=model_meta.get("version", "1.0.0") if container.is_loaded else None,
        model_name=model_meta.get("model_name") if container.is_loaded else None
    )


@router.get("/ready", response_model=HealthResponse, tags=["Monitoring"])
def readiness_check():
    """
    Readiness probe: returns 200 only when the ML model is loaded and ready to serve predictions.
    """
    container = get_model_container()
    if not container.is_loaded:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={
                "code": "MODEL_NOT_READY",
                "message": "ML model is not loaded."
            }
        )
    model_meta = container.metadata or {}
    return HealthResponse(
        status="UP",
        service="prahar-ml-service",
        model_loaded=True,
        model_version=model_meta.get("version", "1.0.0"),
        model_name=model_meta.get("model_name")
    )


@router.post(
    "/predict",
    response_model=PredictionResponse,
    dependencies=[Depends(verify_ml_api_key)],
    responses={
        400: {"model": ErrorResponse},
        401: {"model": ErrorResponse},
        422: {"model": ErrorResponse},
        503: {"model": ErrorResponse}
    },
    tags=["Phishing Detection"]
)
def predict_url(request: PredictionRequest):
    """
    Inspects target URL, extracts lexical/structural features, executes ML classification,
    evaluates rule indicators, and returns a structured risk assessment.
    """
    container = get_model_container()
    if not container.is_loaded:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={
                "code": "MODEL_UNAVAILABLE",
                "message": "ML model artifact is not loaded."
            }
        )

    try:
        return prediction_service.process_url(request.url)
    except Exception as e:
        logger.error("Inference execution failed: %s", str(e), exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail={
                "code": "INFERENCE_ERROR",
                "message": "Failed to execute machine learning inference."
            }
        )


@router.post("/ocr", response_model=OCRResponse, dependencies=[Depends(verify_ml_api_key)], tags=["Inspection"])
async def extract_ocr_from_image(
    file: UploadFile = File(...),
    text_hint: str = Form("")
):
    """
    Extracts text and embedded URLs from an uploaded screenshot or message image.
    """
    content = await file.read(settings.MAX_UPLOAD_BYTES + 1)
    if len(content) > settings.MAX_UPLOAD_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail={
                "code": "PAYLOAD_TOO_LARGE",
                "message": f"Uploaded file exceeds maximum allowed size of {settings.MAX_UPLOAD_BYTES} bytes."
            }
        )
    try:
        res = OCRService.extract_text_and_urls(content, fallback_text=text_hint)
        return OCRResponse(
            success=res["success"],
            extracted_text=res["extracted_text"],
            extracted_urls=res["extracted_urls"],
            detected_language_signals=res["detected_language_signals"]
        )
    except Exception as e:
        logger.error("OCR extraction failed: %s", str(e), exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail={"code": "OCR_ERROR", "message": "Failed to extract text from uploaded image."}
        )


@router.post("/qr", response_model=QRResponse, dependencies=[Depends(verify_ml_api_key)], tags=["Inspection"])
async def decode_qr_image(file: UploadFile = File(...)):
    """
    Decodes QR code from an uploaded image.
    """
    content = await file.read(settings.MAX_UPLOAD_BYTES + 1)
    if len(content) > settings.MAX_UPLOAD_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail={
                "code": "PAYLOAD_TOO_LARGE",
                "message": f"Uploaded file exceeds maximum allowed size of {settings.MAX_UPLOAD_BYTES} bytes."
            }
        )
    try:
        res = OCRService.decode_qr(content)
        return QRResponse(
            success=res["success"],
            qr_detected=res["qr_detected"],
            decoded_url=res["decoded_url"],
            message=res["message"]
        )
    except Exception as e:
        logger.error("QR decode failed: %s", str(e), exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail={"code": "QR_DECODE_ERROR", "message": "Failed to decode QR code from uploaded image."}
        )


@router.get("/model/info", dependencies=[Depends(verify_ml_api_key)], tags=["Monitoring"])
def get_model_info():
    """Returns metadata and training metrics of the currently active model."""
    container = get_model_container()
    if not container.is_loaded:
        return {
            "model_loaded": False,
            "error": container.load_error or "Model not loaded"
        }
    return {
        "model_loaded": True,
        "metadata": container.metadata,
        "feature_count": len(container.feature_names)
    }


@router.get("/model/evaluations", dependencies=[Depends(verify_ml_api_key)], tags=["Monitoring"])
def get_model_evaluations():
    """Returns empirical benchmark evaluations for trained model architectures."""
    eval_dir = Path(__file__).resolve().parent.parent.parent.parent / "evaluation"
    evaluations = {}
    if eval_dir.exists():
        for file in eval_dir.glob("*_eval.json"):
            try:
                with open(file, "r", encoding="utf-8") as f:
                    name = file.stem.replace("_eval", "")
                    evaluations[name] = json.load(f)
            except Exception as e:
                logger.warning("Could not read evaluation file %s: %s", file, e)
    return {"evaluations": evaluations}


@router.post("/features", dependencies=[Depends(verify_ml_api_key)], tags=["Inspection"])
def extract_url_features(request: FeatureExtractionRequest):
    """Returns the raw extracted 30-feature vector for a given URL without running inference."""
    return FeatureService.get_features(request.url)
