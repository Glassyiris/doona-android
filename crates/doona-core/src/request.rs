use crate::Result;
use crate::bridge::Bridge;
use http::{HeaderMap, HeaderValue, Request, header::CONTENT_TYPE};
use http_body_util::BodyExt;
use tower::ServiceExt;

impl Bridge {
    pub fn api(
        &self,
        method: &str,
        path: &str,
        body: Option<String>,
        mut headers: HeaderMap,
    ) -> Result<(u16, String)> {
        headers
            .entry(CONTENT_TYPE)
            .or_insert(HeaderValue::from_static("application/json"));
        let mut request = Request::builder()
            .method(method)
            .uri(path)
            .body(body.unwrap_or_default())?;
        *request.headers_mut() = headers;
        let router = self.runtime.engine().api_router();
        self.runtime.handle().block_on(async {
            let response = router.oneshot(request).await?;
            let status = response.status().as_u16();
            let bytes = response.into_body().collect().await?.to_bytes();
            Ok((status, String::from_utf8(bytes.into())?))
        })
    }
}
