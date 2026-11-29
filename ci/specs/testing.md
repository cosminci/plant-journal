# Pipeline testing

## Strategy

Isolated tests prove affected-component selection and version decisions. Running the actual Dagger pipeline proves that containerized build hooks still work together; a green selection test alone cannot establish that the chosen component's build succeeds.

The pipeline gate checks links in tracked living Markdown. Link only to living documents or external resources. Name repository code and configuration in plain text.
