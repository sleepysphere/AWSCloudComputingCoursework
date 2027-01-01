# EditNoteFunction

Authenticated Java 21 Lambda that updates the `note` attribute in the existing `FileNotes` DynamoDB item.

## Request

- Method: `POST`
- Query: `?key=<URL-encoded S3 key>`
- Header: `Authorization: Bearer <token>`
- Body: raw UTF-8 note text (not JSON)

Example:

```bash
curl -X POST \
  -H "Authorization: Bearer $TOKEN" \
  --data-binary 'Updated note text' \
  'https://YOUR-FUNCTION-URL/?key=example.txt'
```

The update uses `attribute_exists(fileKey)`, so it will not create a new DynamoDB item if the key is missing. It clears `noteVi` to avoid leaving an outdated translation after the English note changes.

## Build

```bash
mvn clean package
```

Upload `target/edit-note-function.jar` to a Java 21 Lambda. Handler:

```text
edu.cloudcomputing26.lambda.EditNoteFunction::handleRequest
```

Suggested timeout: 15 seconds; memory: 512 MB.

## Lambda execution role permissions

Attach `AWSLambdaBasicExecutionRole`, plus this inline policy (replace the account ID if needed):

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {"Effect":"Allow","Action":"dynamodb:UpdateItem","Resource":"arn:aws:dynamodb:us-east-2:320621414688:table/FileNotes"},
    {"Effect":"Allow","Action":"lambda:InvokeFunction","Resource":"arn:aws:lambda:us-east-2:320621414688:function:CheckTokenIsValid"}
  ]
}
```

Configure the Function URL CORS settings consistently with your existing functions. `Cors.HEADERS` is intentionally empty because your current setup handles CORS at the Function URL configuration layer.
