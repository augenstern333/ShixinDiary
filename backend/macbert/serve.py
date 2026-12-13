"""Backward-compatible command for the FastAPI MacBERT server."""
if __package__:
    from .main import main
else:
    from main import main


if __name__ == "__main__":
    main()
