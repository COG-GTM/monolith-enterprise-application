if ($project_number | test("^[1-9][0-9]*$") | not) then
  error("Expected the numeric Snowman project number")
else
  "projects/\($project_number)" as $project |
  {
    "roles/cloudfunctions.serviceAgent": "gcf-admin-robot.iam.gserviceaccount.com",
    "roles/run.serviceAgent": "serverless-robot-prod.iam.gserviceaccount.com",
    "roles/monitoring.notificationServiceAgent": "gcp-sa-monitoring-notification.iam.gserviceaccount.com"
  } as $agents |
  if type != "array" then error("Expected an array of reviewed inherited invocation grants")
  else
    all(.[];
      ($agents[.role] // null) as $domain |
      .scope == $project and $domain != null and
      .member == "serviceAccount:service-\($project_number)@\($domain)"
    )
  end
end
