# Contributing

Issues are welcome: bug reports, questions and ideas.

Pull requests are by arrangement. Please open an issue first and say what you want to change.

## Running the tests

```bash
./gradlew testDebugUnitTest
cd server && pytest
```

The server tests need pytest installed (`python3 -m pip install pytest`). The first Gradle build downloads the sherpa-onnx library from GitHub into `app/libs/`, so it needs network access.
