<#import "../layout.ftl" as layout>
<@layout.email>
  <h2 style="margin-top: 0; color: #1e293b;">${app_name} - ${heading}</h2>
  <p style="color: #334155;">${greeting}</p>
  <p style="color: #334155;">${intro}</p>

  <#if custom_message?? && custom_message?has_content>
  <div style="margin: 14px 0; padding: 12px 14px; background-color: #f8fafc; border-left: 4px solid #0ea5e9; border-radius: 4px; color: #1e293b; white-space: pre-wrap;">${custom_message}</div>
  </#if>

  <table style="width: 100%; border-collapse: collapse; margin: 14px 0; font-size: 14px;">
    <tr>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; background: #f1f5f9; width: 130px; font-weight: 600; color: #334155;">${label_title}</td>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; color: #0f172a;"><strong>${item_title}</strong></td>
    </tr>
    <#if item_description?? && item_description?has_content>
    <tr>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; background: #f1f5f9; font-weight: 600; color: #334155; vertical-align: top;">${label_description}</td>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; color: #334155; white-space: pre-wrap;">${item_description}</td>
    </tr>
    </#if>
    <#if item_meta?? && item_meta?has_content>
    <tr>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; background: #f1f5f9; font-weight: 600; color: #334155; vertical-align: top;">${label_meta}</td>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; color: #334155; white-space: pre-wrap;">${item_meta}</td>
    </tr>
    </#if>
    <tr>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; background: #f1f5f9; font-weight: 600; color: #334155;">${label_sender}</td>
      <td style="padding: 8px 10px; border: 1px solid #e2e8f0; color: #334155;">${sender_display}</td>
    </tr>
  </table>

  <p style="margin: 18px 0;">
    <a href="${item_url}" style="display: inline-block; padding: 10px 18px; background-color: #10b981; color: #ffffff; text-decoration: none; border-radius: 6px; font-weight: 600;">${label_open_link}</a>
  </p>
  <p style="font-size: 12px; color: #64748b; margin-top: 12px;">${login_required_note}</p>
</@layout.email>
