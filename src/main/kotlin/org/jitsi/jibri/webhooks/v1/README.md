# Jibri 'Webhooks'

Jibri supports being configured with a list of base URLs on which it will hit certain endpoints with data.  These are
not "true" webhooks as the endpoints are hard-coded, instead Jibri defines a "contract" which it expect a subscriber
to implement at the given base URL.  Information about this contract is below.

### Status updates
Jibri pushes status updates consisting of its "busy status" (whether it is busy or idle) and its health.  These updates
are sent periodically every minute and every time the status changes.

URL: `/v1/status`

method: `POST`

Data constraints:
```$json
{
    "jibriId":"[String]",
    "status":{
        "busyStatus":"[a String value of ComponentBusyStatus: (BUSY|IDLE|EXPIRED)]",
        "health": {
            "healthStatus":"[a String value of ComponentHealthStatus: (HEALTHY|UNHEALTHY)",
            "details": [A map of String to ComponentHealthDetails giving optional details of sub-component's health]
        }
    }
}
```

Data example:
```$json
{
    "jibriId":"jibri_id",
    "status":{
        "busyStatus":"IDLE",
        "health":{
            "healthStatus":"HEALTHY",
            "details":{}
        }
    }
}
```

Success response:

Code: `200 OK`

Data: body will be ignored

### Session status updates
Jibri pushes the status of a session (started with the HTTP API) when the session starts, stops or fails.

URL: `/v1/session/status`

method: `POST`

Data: `{"jibriId": "[String]", "session": [a JibriSessionStatus]}`

Success response:

Code: `200 OK`

Data: body will be ignored

This endpoint is optional. When a subscriber answers `404 Not Found`, Jibri does not send it more session status
updates until Jibri restarts, or until a status update to that subscriber fails. Jibri continues to send it the
status updates above. A subscriber that implements this endpoint must not answer `404 Not Found` for other errors,
for example for a session that it does not know.
