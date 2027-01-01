# DeleteObjectFunction + Cloud26DBDeleteStateMachine

This project contains the authenticated request Lambda and the Standard Step Functions state-machine definition that performs the delete with compensation. The workflow backs up the S3 object first, deletes the original, then deletes the `FileNotes` DynamoDB row. If deleting the DynamoDB row fails, it restores the original object from the backup. If restoration itself fails, the backup is deliberately retained for manual recovery.

## Request Lambda

- Method: `POST`
- Query: `?key=<URL-encoded S3 key>`
- Header: `Authorization: Bearer <token>`
- Body: empty

Example:

```bash
curl -X POST \
  -H "Authorization: Bearer $TOKEN" \
  'https://YOUR-FUNCTION-URL/?key=example.txt'
```

Build:

```bash
mvn clean package
```

Upload `target/delete-object-function.jar` to a Java 21 Lambda. Handler:

```text
edu.cloudcomputing26.lambda.DeleteObjectFunction::handleRequest
```

Suggested Lambda timeout: 45 seconds; memory: 512 MB. The function waits up to 20 seconds for the Standard workflow, then returns HTTP 504 with the execution ARN if it is still running. A 504 does not mean the workflow stopped.

## Create the state machine

Create a **Standard** state machine named `Cloud26DBDeleteStateMachine` in `us-east-2`. Paste/import `state-machine/Cloud26DBDeleteStateMachine.asl.json`. Use a dedicated execution role with the policy below.

### Step Functions execution role

Trust relationship:

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Principal": {"Service": "states.amazonaws.com"},
    "Action": "sts:AssumeRole"
  }]
}
```

Permissions (replace account ID if needed):

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"],
      "Resource": "arn:aws:s3:::cloud26-duyvo-bucket/*"
    },
    {
      "Effect": "Allow",
      "Action": "dynamodb:DeleteItem",
      "Resource": "arn:aws:dynamodb:us-east-2:320621414688:table/FileNotes"
    }
  ]
}
```

### Request Lambda execution role

Attach `AWSLambdaBasicExecutionRole`, plus this inline policy:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["states:StartExecution", "states:DescribeExecution"],
      "Resource": [
        "arn:aws:states:us-east-2:320621414688:stateMachine:Cloud26DBDeleteStateMachine",
        "arn:aws:states:us-east-2:320621414688:execution:Cloud26DBDeleteStateMachine:*"
      ]
    },
    {
      "Effect": "Allow",
      "Action": "lambda:InvokeFunction",
      "Resource": "arn:aws:lambda:us-east-2:320621414688:function:CheckTokenIsValid"
    }
  ]
}
```

## Function URL

Create a Function URL with the same CORS configuration as your existing functions. The `Cors` helper intentionally emits no duplicate CORS headers because the Function URL configuration handles them. Configure allowed methods to include `POST` and `OPTIONS`, and allowed headers to include `authorization`.

## Important operational notes

- The workflow uses a temporary backup prefix: `_cloud26-delete-backups/`. Your current list Lambda lists S3 objects without filtering that prefix. A backup can therefore briefly appear in the file list while a deletion is running; filter this prefix out in `S3ListFunction` when wiring the frontend.
- S3 versioning is not required; the workflow uses a temporary copy as its compensation backup.
- If the workflow reports `CompensationFailed`, do not delete the backup object. It is the remaining recovery copy. Inspect the execution input for `backupKey` and restore it manually if needed.
- This workflow handles ordinary S3 objects using `CopyObject`; S3 single-copy operations have a 5 GB object-size limit. For objects larger than 5 GB, use multipart copy instead.
- There is a narrow distributed-systems edge case if DynamoDB reports an ambiguous failure after actually committing the delete. Review the execution history before manually retrying a failed delete.
