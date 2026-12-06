package com.ehviewer.core.source.htmanga

// 夹具全部来自 2026-12-06 实抓页面（节选：只保留解析要用到的块，去掉广告/脚本）。

/** 列表页：两条 li.gallary_item + paginator（第 2 页，共 15396 页） */
internal val LIST_HTML = """<li class="li gallary_item">
						<div class="pic_box cate-1">
							<a href="/photos-index-aid-410062.html" title="(C93) [まりも屋 (もりまりも)] 聖女ジャンヌメイドでご奉仕 (Fate／Grand Order) [中国翻訳]"><img alt="(C93) [まりも屋 (もりまりも)] 聖女ジャンヌメイドでご奉仕 (Fate／Grand Order) [中国翻訳]" src="//t4.qy0.ru/data/t/4100/62/17964921136819586.webp" /></a>													</div>
						<div class="info">
							<div class="title">
								<a href="/photos-index-aid-410062.html" title="(C93) [まりも屋 (もりまりも)] 聖女ジャンヌメイドでご奉仕 (Fate／Grand Order) [中国翻訳]">(C93) [まりも屋 (もりまりも)] 聖女ジャンヌメイドでご奉仕 (Fate／Grand Order) [中国翻訳]</a>
							</div>
							<div class="info_col">
								26張圖片，
																創建於2026-12-06																
							</div>
							<div class="pic_ctl">
															</div>
						</div>
					</li>
<li class="li gallary_item">
						<div class="pic_box cate-12">
							<a href="/photos-index-aid-410061.html" title="[惑星ノスタルジー (常磐緑)] 幼馴染の双子ギャルに乳首を開発された俺 3 [DL版]"><img alt="[惑星ノスタルジー (常磐緑)] 幼馴染の双子ギャルに乳首を開発された俺 3 [DL版]" src="//t4.qy0.ru/data/t/4100/61/17964921043586183.webp" /></a>													</div>
						<div class="info">
							<div class="title">
								<a href="/photos-index-aid-410061.html" title="[惑星ノスタルジー (常磐緑)] 幼馴染の双子ギャルに乳首を開発された俺 3 [DL版]">[惑星ノスタルジー (常磐緑)] 幼馴染の双子ギャルに乳首を開発された俺 3 [DL版]</a>
							</div>
							<div class="info_col">
								52張圖片，
																創建於2026-12-06																
							</div>
							<div class="pic_ctl">
															</div>
						</div>
					</li>
<div class="f_left paginator">
					 <span class="prev"><a href="/albums-index-page-1.html">&lt;前頁</a></span>  <a href="/albums-index-page-1.html">1</a>  <span class="thispage">2</span>  <a href="/albums-index-page-3.html">3</a>  <a href="/albums-index-page-4.html">4</a>  <a href="/albums-index-page-5.html">5</a>  <a href="/albums-index-page-6.html">6</a>  <a href="/albums-index-page-15396.html">15396</a>  <span class="next"><a href="/albums-index-page-3.html">後頁&gt;</a></span> 			</div>"""

/** 详情页：标题/封面/分类/页数/标签/上传者 + 2 个缩略图 + 缩略图分页 */
internal val DETAIL_HTML = """<div id="bodywrap" class="userwrap">
    <h2>[BANANA☆COMIC(プラウドバナナ)]ゴブリン性畜3</h2>
    <div class="asTB">
        <div class="asTBcell uwthumb">
            <img alt="[BANANA☆COMIC(プラウドバナナ)]ゴブリン性畜3" src="////t4.qy0.ru/data/t/4100/84/17964943351584273.webp" width="240" height="302">
            
            <div style="display:none">同人誌／漢化2</div><a id="reader-btn" class="btn" style="width:130px;" href="/photos-slide-aid-410084.html">下拉閱讀</a>            						<a class="btn" style="width:130px;" onclick="Mui.box.show('/users-addfav-id-410084.html',true);">加入書架</a>
									<div id="ads" class="ads pcd_ad ad Flagrow-Ads-under-header download_btns"><a class="btn" style="width:130px;" href="/download-index-aid-410084.html">下載漫畫</a></div>
			
        </div>
        <div class="asTBcell uwconn">
            <label>分類：同人誌／漢化</label><label>頁數：62P</label><label title="收藏這部作品的會員人數(每 10 分鐘更新)">收藏：643</label><label title="複製後可在評論/簡介/搜索中引用此作品">編號：wnacg410084</label>
            <div class="addtags">標籤：<a class="tagshow" href="/albums-index-tag-%E3%83%97%E3%83%A9%E3%82%A6%E3%83%89%E3%83%90%E3%83%8A%E3%83%8A.html">プラウドバナナ</a><a class="tagshow" href="/albums-index-tag-%E5%93%A5%E5%B8%83%E6%9E%97.html">哥布林</a><a class="tagshow" href="/albums-index-tag-%E5%BC%82%E7%A7%8D%E5%A5%B8.html">异种奸</a><a class="tagshow" href="/albums-index-tag-%E5%87%8C%E8%BE%B1.html">凌辱</a><a class="tagshow" href="/albums-index-tag-%E6%81%B6%E5%A0%95.html">恶堕</a><a class="tagshow" href="/albums-index-tag-%E7%B2%BE%E7%81%B5.html">精灵</a><a class="tagshow" href="/albums-index-tag-%E5%B7%A8%E4%B9%B3.html">巨乳</a><a onclick="alert('權限不足:僅投稿者本人與漫畫創作者可添加標籤')" class="btnNarrow" style="margin-left:15px;">+TAG</a>				<label class="inline_edit f_r" style="display:none;">
					<a onclick="Madmin.inline_edit(this,'/albums-add_tags_inline-id-410084.html')" class="btnNarrow" style="display:none;">+TAG</a>
					<a onclick="Mui.box.show('/albums-add_tags_inline-id-410084.html')" class="btnNarrow">+TAG</a>
				</label>
			</div>
                        
            <p id="rm-state" style="display:none;"></p>
            <p style="overflow-wrap:anywhere;word-break:break-word;">簡介：</p>
        </div>
        <div class="asTBcell uwuinfo">
            <a href="/albums-user-uid-463068.html"><img src="/themes/weitu/images/no_avatar.jpg" class="img_108x108 f_l" >
            <p>HonkakuNTR</p></a>
            <p>投搞作品 <font color="#D70202">49</font> 部</p>
            <p>關注 <font color="#1382EB">0</font></p>
            <p>粉絲 <font color="#F204A1">34</font></p>
            
			<a class="" href="javascript:;" onclick="Mui.box.show('/users-addgz-u-463068.html')"><img style="margin-right:0px;" src="themes/weitu/images/guanzhupic.png" /></a><a class="" href="/users-users_sxsend-u-463068.html"><img style="margin-right:0px;" src="themes/weitu/images/sixinpin.png" /></a>
            <div>簽名：Ta還沒有簽名！</div>

        </div>
    </div>
</div>
<div id="bodywrap" class="cc">
  	<div class="cc filter">
		    </div>
  	<div class="grid">
		<div class="gallary_wrap tb">
			<ul class="cc">
      				<li class="li tb gallary_item">
					
					<li class="li tb gallary_item">
					
					<div class="pic_box tb"><a href="/photos-view-id-36458007.html">
                <img src="//t4.qy0.ru/data/t/4100/84/17964943351584273.webp" alt="[BANANA☆COMIC(プラウドバナナ)]ゴブリン性畜3_001" /></a></div>
					<div class="info">
						<div class="title tb">
												    <span class="cover">封面</span>						    <span class="name tb">001</span>
												</div>
						<div class="info_col">
																					上傳於2026-12-06													</div>
						<div class="pic_ctl">
																				</div>
					</div>
				</li><li class="li tb gallary_item">
					
					<div class="pic_box tb"><a href="/photos-view-id-36458005.html">
                <img src="//t4.qy0.ru/data/t/4100/84/17964943339628854.webp" alt="[BANANA☆COMIC(プラウドバナナ)]ゴブリン性畜3_002" /></a></div>
					<div class="info">
						<div class="title tb">
												    						    <span class="name tb">002</span>
												</div>
						<div class="info_col">
																					上傳於2026-12-06													</div>
						<div class="pic_ctl">
																				</div>
					</div>
				</li><div class="f_left paginator">
				 <span class="thispage">1</span>  <a href="/photos-index-page-2-aid-410084.html">2</a>  <a href="/photos-index-page-3-aid-410084.html">3</a>  <a href="/photos-index-page-4-aid-410084.html">4</a>  <a href="/photos-index-page-5-aid-410084.html">5</a>  <a href="/photos-index-page-6-aid-410084.html">6</a>  <span class="next"><a href="/photos-index-page-2-aid-410084.html">後頁&gt;</a></span> 				</div>"""

/** 阅读页：JS 数组里的图片地址（带 verify 签名，引号是转义过的 \"） */
internal val GALLERY_HTML = """t_img_host=\"\";");
document.writeln("		var imglist = [{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/001.webp?verify=1796515200-icC5F4UWRQoqlFfadQ573MI-2CXiwSwIp85U1jyPRXE\", caption: \"[001]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/002.webp?verify=1796515200-6rnsFuYFbu8R8Btd_8lJ1liHiachhzaN8mLQ9f1heAk\", caption: \"[002]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/003.webp?verify=1796515200-D8qfRxEg16Urosnd7czF51auny0cN72fTdk6RlHrZ74\", caption: \"[003]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/004.webp?verify=1796515200-leTXHrM6XeL6nA_34k57g-_8w3CojcC0Sg7auCV5USs\", caption: \"[004]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/005.webp?verify=1796515200-PFJ1iRYKiCJnGUdWdHqHTp10ROibmCJoxQbuAAp4UWk\", caption: \"[005]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/006.webp?verify=1796515200-MoqgVZYbN1ThoJx1LzBdF9qU75pH9a9x4pCuenBLaUk\", caption: \"[006]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/007.webp?verify=1796515200-gOAfPK9Zd3n8pU_ry9huvhxVSqpzS8fSgN1eCsVpNiE\", caption: \"[007]\"},{ url: fast_img_host+\"//img5.qy0.ru/data/4100/84/008.webp?verify=1796515200-lyHuA6iQNBjibvYh1iK_MX7vddcHCywcNL2xwXHXs_c\", caption: \"[008]\"},"""

/** 空列表页 */
internal val EMPTY_HTML = """<html><body><div class="bodywrap"><div class="grid"><div class="gallary_wrap"><ul class="cc"></ul></div></div></div></body></html>"""

/** 验证码页：没有任何 gallary_item */
internal val CAPTCHA_HTML = """<html><body><div class="alert">請輸入驗證碼後繼續</div><form id="captcha"><input name="code"></form></body></html>"""
