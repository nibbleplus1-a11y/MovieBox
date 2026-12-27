from api import app

if __name__ == "__main__":
    import os
    import uvicorn
    uvicorn.run("main:app", host="0.0.0.0", port=8000, reload=bool(os.getenv("UVICORN_RELOAD")))
